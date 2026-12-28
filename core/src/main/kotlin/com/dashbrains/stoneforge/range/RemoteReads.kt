package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.raft.CallTime
import com.dashbrains.stoneforge.raft.PeerStream
import com.dashbrains.stoneforge.raft.PendingCalls
import com.dashbrains.stoneforge.raft.RangeRead
import com.dashbrains.stoneforge.raft.RangeReadResult
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.storage.OutsideRangeException
import java.util.Random
import java.util.concurrent.CompletableFuture

internal const val READ_ATTEMPT_TICKS = 10

/** Reads can try another replica even if an earlier request reached its target. Runs on the routing executor. */
internal class RemoteReads(
    private val nodeId: String,
    private val locations: RangeLocations,
    private val pending: PendingCalls,
    private val random: Random,
    private val send: (String, Long, ReplicaMessage.Call) -> PeerStream?,
) {
    private val unanswered = mutableMapOf<Long, Attempt>()

    fun read(rangeId: Long, read: RangeRead, consistency: Consistency, time: CallTime): CompletableFuture<RangeReadResult> =
        pending.start(Read(rangeId, read, consistency, time))

    fun receive(sender: String, rangeId: Long, message: ReplicaMessage.Call) {
        val attempt = unanswered[message.callId]?.takeIf { it.target == sender && it.read.rangeId == rangeId } ?: return
        attempt.read.receive(message)
    }

    fun connectionLost(stream: PeerStream) {
        unanswered.values.filter { it.stream === stream }.forEach { it.read.refused(it.id) }
    }

    private inner class Read(
        val rangeId: Long,
        private val operation: RangeRead,
        private val consistency: Consistency,
        time: CallTime,
    ) : PendingCalls.RoutedCall<RangeReadResult>(pending, time) {
        private val attempted = mutableSetOf<String>()
        private val open = mutableSetOf<Long>()
        private var firstBestEffort: Long? = null
        private var expiresAt = 0
        private var fallback = false

        override fun begin() = tryNext()

        override fun onWait() {
            if (open.isNotEmpty() && time.ticksLeft > expiresAt) return

            // A best-effort answer can arrive while fallback reads run. It can still serve the call.
            clearAttempts(keepBestEffort = true)
            tryNext()
        }

        fun receive(message: ReplicaMessage.Call) {
            when (message) {
                is ReplicaMessage.ReadAnswer -> finish(message.result)
                is ReplicaMessage.ReadMoved -> fail(OutsideRangeException())
                is ReplicaMessage.CallFailed -> refused(message.callId)
                else -> Unit
            }
        }

        fun refused(id: Long) {
            unanswered.remove(id)
            if (firstBestEffort == id) firstBestEffort = null
            if (open.remove(id) && open.isEmpty()) tryNext()
        }

        private fun tryNext() {
            val location = locations[rangeId] ?: return
            val knownHolders = locations.holdersOf(rangeId)
            val members = location.members
            val candidates = when (consistency) {
                Consistency.STRONG -> listOfNotNull(location.leader) + members.voting
                Consistency.EVENTUAL -> (members.all intersect knownHolders) + members.all
                Consistency.BEST_EFFORT -> if (fallback) (members.all intersect knownHolders) + members.all
                    else listOfNotNull(location.leader) + members.voting
            }
            for (target in candidates) {
                if (target == nodeId || !attempted.add(target)) continue

                val requestConsistency = if (fallback) Consistency.EVENTUAL else consistency
                val ticks = minOf(time.ticksLeft, if (requestConsistency == Consistency.BEST_EFFORT) READ_ATTEMPT_TICKS - 2 else READ_ATTEMPT_TICKS)
                val id = generateSequence(random::nextLong).first { it !in unanswered }
                val stream = send(target, rangeId, ReplicaMessage.ReadRequest(id, requestConsistency, ticks, operation)) ?: continue
                open += id
                unanswered[id] = Attempt(id, target, stream, this)
                expiresAt = time.ticksLeft - READ_ATTEMPT_TICKS
                if (!fallback) {
                    if (consistency == Consistency.BEST_EFFORT) {
                        firstBestEffort = id
                        fallback = true
                        attempted.clear()
                        attempted += target
                    }
                    return
                }
            }
            if (open.isEmpty()) attempted.clear()
        }

        override fun giveUp() = fail(StoreException.Unavailable())

        override fun forget() {
            super.forget()
            clearAttempts()
        }

        private fun clearAttempts(keepBestEffort: Boolean = false) {
            val preferred = firstBestEffort
            for (id in open) if (id != preferred) unanswered.remove(id)
            open.clear()
            if (!keepBestEffort) {
                preferred?.let(unanswered::remove)
                firstBestEffort = null
            }
        }
    }

    private class Attempt(val id: Long, val target: String, val stream: PeerStream, val read: Read)
}
