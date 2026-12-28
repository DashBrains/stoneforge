package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.network.HoldingsCodec
import com.dashbrains.stoneforge.network.NodeMessage
import com.dashbrains.stoneforge.raft.PeerStream

private const val REPORT_PART_BYTES = 1024 * 1024
private const val REPLY_WAIT_TICKS = 5L
private const val MAX_UNCONFIRMED_REPORTS = 16

/** Publishes holdings and assembles peer reports on the routing executor. */
internal class RangeAdvertisements(
    private val nodeId: String,
    private val incarnation: Long,
    private val locations: RangeLocations,
    private val streams: () -> Map<String, PeerStream>,
    private val send: (String, NodeMessage) -> PeerStream?,
) {
    private val outgoing = mutableMapOf<String, Outgoing>()
    private val incoming = mutableMapOf<String, Received>()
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
        val update = NodeMessage.Holdings(incarnation, sent.revision, part, sent.parts.size, sent.full, content.reports, content.removed)
        if (send(peer, update) !== status.stream) {
            status.startAgain()
            return
        }

        sent.nextPart++
        if (sent.nextPart < sent.parts.size) return
        sent.expiresAt = tick + REPLY_WAIT_TICKS
        status.unconfirmed += sent
        if (status.unconfirmed.size > MAX_UNCONFIRMED_REPORTS) status.unconfirmed.removeFirst()
    }

    /**
     * The next report contains only what changed since the confirmed one. A confirmation can take so long that a full
     * report has followed meanwhile, and it counts nevertheless.
     */
    fun acknowledge(sender: String, ack: NodeMessage.HoldingsAck) {
        val status = outgoing[sender] ?: return
        // A late report of the process before this one has replaced what the other node knew.
        if (ack.incarnation != incarnation) return status.startAgain()

        val sent = status.unconfirmed.find { it.revision == ack.revision } ?: return
        status.unconfirmed.removeIf { it.revision <= ack.revision }
        status.confirmed = sent.holdings
        if (status.pending?.isSent == true) status.pending = null
    }

    fun receive(sender: String, update: NodeMessage.Holdings) {
        if (update.parts <= 0 || update.part !in 0 until update.parts) return
        val previous = incoming[sender]?.takeIf { it.incarnation == update.incarnation }
        if (previous == null && !update.full) return

        // Nothing tells whether another incarnation is older or newer. If it is older, the confirmation makes
        // the current process send all its ranges again.
        val current = if (previous == null || update.revision > previous.revision) {
            Received(update.incarnation, update.revision, update.parts, update.full).also { incoming[sender] = it }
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
        send(sender, NodeMessage.HoldingsAck(update.incarnation, update.revision))
    }

    /** Bound each envelope. One range can have two large split keys and must fit even on its own. */
    private fun partsOf(reports: List<RangeHolding>, removed: Set<Long>): List<Part> {
        val parts = mutableListOf<Part>()
        var part = Part()
        var bytes = 0
        for (report in reports) {
            val size = HoldingsCodec.sizeOf(report)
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

        /** The latest reports whose parts have all left, the oldest first. */
        val unconfirmed = ArrayDeque<Sent>()

        /** The next report contains everything. */
        fun startAgain() {
            pending = null
            confirmed = null
            unconfirmed.clear()
        }
    }

    private class Sent(val revision: Long, val full: Boolean, val parts: List<Part>, val holdings: Map<Long, RangeHolding>) {
        var nextPart = 0
        var expiresAt = 0L
        val isSent: Boolean get() = nextPart == parts.size
    }

    private class Received(val incarnation: Long, val revision: Long, val parts: Int, val full: Boolean) {
        val received = mutableMapOf<Int, NodeMessage.Holdings>()
        var complete = false
    }
}
