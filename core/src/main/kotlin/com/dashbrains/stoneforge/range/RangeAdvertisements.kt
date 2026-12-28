package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.network.RangeMessageCodec
import com.dashbrains.stoneforge.raft.PeerStream
import com.dashbrains.stoneforge.raft.ReplicaMessage

private const val REPORT_PART_BYTES = 1024 * 1024
private const val REPLY_WAIT_TICKS = 5L

/** Publishes holdings and assembles peer reports on the routing executor. */
internal class RangeAdvertisements(
    private val nodeId: String,
    private val incarnation: Long,
    private val locations: RangeLocations,
    private val streams: () -> Map<String, PeerStream>,
    private val send: (String, ReplicaMessage) -> PeerStream?,
) {
    private val outgoing = mutableMapOf<String, Outgoing>()
    private val incoming = mutableMapOf<String, MutableMap<Long, Received>>()
    private var own = emptyMap<Long, RangeHolding>()
    private var tick = 0L
    private var nextRevision = 0L

    fun publish(holdings: List<RangeHolding>) {
        tick++
        val current = holdings.associateBy { it.range.id }
        val changed = holdings.filter { it.changedSince(own[it.range.id]) }
        val removed = own.keys - current.keys
        locations.update(nodeId, changed, removed, full = false)
        own = current

        val connected = streams()
        outgoing.keys.retainAll(connected.keys)
        for ((peer, stream) in connected) {
            val status = outgoing[peer]?.takeIf { it.stream === stream } ?: Outgoing(stream).also { outgoing[peer] = it }
            publish(peer, status, current)
        }
    }

    private fun publish(peer: String, status: Outgoing, current: Map<Long, RangeHolding>) {
        val pending = status.pending
        if (pending != null) {
            if (pending.nextPart < pending.parts.size) return sendPart(peer, status, pending)
            if (pending.expiresAt > tick) return
        }

        val previous = status.confirmed
        val full = previous == null || pending != null
        val reports = if (full) current.values.toList() else current.values.filter { it.changedSince(previous[it.range.id]) }
        val removed = if (full) emptySet() else previous.keys - current.keys
        if (!full && reports.isEmpty() && removed.isEmpty()) return

        val next = Sent(++nextRevision, full, partsOf(reports, removed), current)
        status.pending = next
        sendPart(peer, status, next)
    }

    /** Leave room on the connection for calls and Raft while sending a large report. */
    private fun sendPart(peer: String, status: Outgoing, sent: Sent) {
        val part = sent.nextPart
        val content = sent.parts[part]
        val update = ReplicaMessage.Holdings(incarnation, sent.revision, part, sent.parts.size, sent.full, content.reports, content.removed)
        if (send(peer, update) !== status.stream) {
            status.confirmed = null
            status.pending = null
            return
        }

        sent.nextPart++
        if (sent.nextPart == sent.parts.size) sent.expiresAt = tick + REPLY_WAIT_TICKS
    }

    fun acknowledge(sender: String, ack: ReplicaMessage.HoldingsAck) {
        if (ack.incarnation != incarnation) return

        val status = outgoing[sender] ?: return
        val pending = status.pending?.takeIf { it.revision == ack.revision && it.nextPart == it.parts.size } ?: return
        status.pending = null
        status.confirmed = pending.holdings
    }

    fun receive(sender: String, update: ReplicaMessage.Holdings) {
        if (update.parts <= 0 || update.part !in 0 until update.parts) return
        val reports = incoming.getOrPut(sender, ::mutableMapOf)
        val previous = reports[update.incarnation]
        if (previous == null && !update.full) return

        // An earlier process can still have packets in flight. Its report must not prevent the
        // current process from sending changes. The range revisions still reject old facts.
        val current = if (previous == null || update.revision > previous.revision) {
            Received(update.revision, update.parts, update.full).also { reports[update.incarnation] = it }
        } else {
            previous
        }
        if (update.revision != current.revision || update.parts != current.parts || current.complete) return

        current.received.putIfAbsent(update.part, update)
        if (current.received.size != current.parts) return

        val parts = current.received.values
        locations.update(sender, parts.flatMap { it.reports }, parts.flatMap { it.removed }.toSet(), current.full)
        current.complete = true
        current.received.clear()
        send(sender, ReplicaMessage.HoldingsAck(update.incarnation, update.revision))
    }

    /** Bound each envelope. One range can have two large split keys and must fit even on its own. */
    private fun partsOf(reports: List<RangeHolding>, removed: Set<Long>): List<Part> {
        val parts = mutableListOf<Part>()
        var part = Part()
        var bytes = 0
        for (report in reports) {
            val size = RangeMessageCodec.holdingSize(report)
            if (bytes > 0 && bytes + size > REPORT_PART_BYTES) {
                parts += part
                part = Part()
                bytes = 0
            }
            part.reports += report
            bytes += size
        }
        for (id in removed) {
            if (bytes + Long.SIZE_BYTES > REPORT_PART_BYTES) {
                parts += part
                part = Part()
                bytes = 0
            }
            part.removed += id
            bytes += Long.SIZE_BYTES
        }
        if (bytes > 0 || parts.isEmpty()) parts += part

        return parts
    }

    private class Part(val reports: MutableList<RangeHolding> = mutableListOf(), val removed: MutableSet<Long> = mutableSetOf())

    private class Outgoing(val stream: PeerStream) {
        var pending: Sent? = null
        var confirmed: Map<Long, RangeHolding>? = null
    }

    private class Sent(val revision: Long, val full: Boolean, val parts: List<Part>, val holdings: Map<Long, RangeHolding>) {
        var nextPart = 0
        var expiresAt = 0L
    }

    private class Received(val revision: Long, val parts: Int, val full: Boolean) {
        val received = mutableMapOf<Int, ReplicaMessage.Holdings>()
        var complete = false
    }
}
