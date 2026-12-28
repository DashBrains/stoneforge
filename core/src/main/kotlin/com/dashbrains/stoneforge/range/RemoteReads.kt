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
import java.util.concurrent.ConcurrentHashMap

internal const val READ_ATTEMPT_TICKS = 10

/** Reads can try another replica even if an earlier request reached its target. Runs on the routing executor. */
internal class RemoteReads(
    private val nodeId: String,
    private val locations: RangeLocations,
    private val pending: PendingCalls,
    private val random: Random,
    private val send: (String, Long, ReplicaMessage.Call) -> PeerStream?,
) {
    /** Changes on the routing executor alone, but any thread may look a request up. */
    private val unanswered = ConcurrentHashMap<Long, Attempt>()

    /** Like [com.dashbrains.stoneforge.raft.LeaderCalls.awaits]. */
    fun awaits(callId: Long): Boolean = unanswered.containsKey(callId)

    /** Fails with the plain [StoreException], without the one that a dependent stage would put around it. */
    fun <T> read(rangeId: Long, read: RangeRead, consistency: Consistency, time: CallTime, decode: (RangeReadResult) -> T): CompletableFuture<T> =
        pending.start(Read(rangeId, read, consistency, time, decode))

    fun receive(sender: String, rangeId: Long, message: ReplicaMessage.Call) {
        val attempt = unanswered[message.callId]?.takeIf { it.target == sender && it.read.rangeId == rangeId } ?: return
        attempt.read.receive(message)
    }

    fun connectionLost(stream: PeerStream) {
        unanswered.values.filter { it.stream === stream }.forEach { it.read.refused(it.id) }
    }

    private inner class Read<T>(
        val rangeId: Long,
        private val operation: RangeRead,
        private val consistency: Consistency,
        time: CallTime,
        private val decode: (RangeReadResult) -> T,
    ) : PendingCalls.RoutedCall<T>(pending, time) {
        private val attempted = mutableSetOf<String>()

        /** Every request without an answer. Any of them can still serve the call, because all began after it. */
        private val sent = mutableSetOf<Long>()

        /** The requests that the next attempt still waits for. */
        private val open = mutableSetOf<Long>()
        private var expiresAt = 0

        /** With this many ticks left, a best-effort read no longer waits for the leader and takes what any holder has. */
        private var fallbackAt = 0
        private var fallback = false

        override fun begin() {
            fallbackAt = time.ticksLeft - READ_ATTEMPT_TICKS
            tryNext()
        }

        override fun onWait() {
            if (open.isNotEmpty() && time.ticksLeft > expiresAt) return

            open.clear()
            tryNext()
        }

        fun receive(message: ReplicaMessage.Call) {
            when (message) {
                is ReplicaMessage.ReadAnswer -> finish(decode(message.result))
                is ReplicaMessage.ReadMoved -> fail(OutsideRangeException())
                is ReplicaMessage.CallFailed -> refused(message.callId)
                else -> Unit
            }
        }

        fun refused(id: Long) {
            unanswered.remove(id)
            sent.remove(id)
            if (open.remove(id) && open.isEmpty()) tryNext()
        }

        private fun tryNext() {
            val location = locations[rangeId] ?: return
            if (consistency == Consistency.BEST_EFFORT && !fallback && time.ticksLeft <= fallbackAt) {
                fallback = true
                attempted.clear()
                // They had their time, so the others come first.
                sent.mapNotNullTo(attempted) { unanswered[it]?.target }
            }

            val members = location.members.nodeIds
            val voters = location.members.votingNodeIds
            // In random order, so that the nodes without a copy do not all ask the same one.
            val holders = (members intersect locations.holdersOf(rangeId)).shuffled(random) + members
            val candidates = when (consistency) {
                Consistency.STRONG -> listOfNotNull(location.leader) + voters
                Consistency.EVENTUAL -> holders
                Consistency.BEST_EFFORT -> if (fallback) holders else listOfNotNull(location.leader) + voters
            }
            for (target in candidates) {
                if (target == nodeId || !attempted.add(target)) continue

                val requestConsistency = if (fallback) Consistency.EVENTUAL else consistency
                val ticks = when (requestConsistency) {
                    Consistency.STRONG -> time.ticksLeft
                    Consistency.EVENTUAL -> minOf(time.ticksLeft, READ_ATTEMPT_TICKS)
                    Consistency.BEST_EFFORT -> minOf(time.ticksLeft, time.ticksLeft - fallbackAt - 2).coerceAtLeast(1)
                }
                val id = generateSequence(random::nextLong).first { !awaits(it) }
                // Before the request leaves, because the answer finds the attempt by its ID on another thread.
                val attempt = Attempt(id, target, this).also { unanswered[id] = it }
                attempt.stream = send(target, rangeId, ReplicaMessage.ReadRequest(id, requestConsistency, ticks, operation))
                if (attempt.stream == null) {
                    unanswered.remove(id)
                    continue
                }
                sent += id
                open += id
                expiresAt = if (requestConsistency == Consistency.BEST_EFFORT) fallbackAt else time.ticksLeft - READ_ATTEMPT_TICKS
                if (!fallback) return
            }
            if (open.isEmpty()) attempted.clear()
        }

        override fun giveUp() = fail(StoreException.Unavailable())

        override fun forget() {
            super.forget()
            sent.forEach(unanswered::remove)
        }
    }

    private class Attempt(val id: Long, val target: String, val read: Read<*>) {
        var stream: PeerStream? = null
    }
}
