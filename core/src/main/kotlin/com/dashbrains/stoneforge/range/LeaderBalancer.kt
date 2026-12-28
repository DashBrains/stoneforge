package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.raft.Replica
import io.microraft.executor.RaftNodeExecutor
import org.slf4j.LoggerFactory
import java.time.Clock
import java.util.Random
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Short, because each check moves at most one range and a node can have a thousand of them to hand over. */
private const val MIN_INTERVAL_MILLIS = 100L

/** A restarted node can be ready for one range and not yet for another. */
private const val UNREADY_TARGET_DELAY_MILLIS = 1_000L

/** Writes to the range had to wait for nothing, so the next attempt takes longer to come. */
private const val FAILED_TARGET_DELAY_MILLIS = 5_000L

private val logger = LoggerFactory.getLogger(LeaderBalancer::class.java)

/**
 * Spreads the leaders of the ranges over the nodes. Each node counts leaders from the range
 * directory and decides which of its own ranges to hand over, one at a time.
 *
 * Only a voter can lead a range, and the ranges have different voters. A node therefore compares itself only
 * with the voters of the ranges that it leads. It can still pass its surplus on to others, one node at a time.
 *
 * It leaves a range alone that has more than [voterCount] voters. One of them is about to leave and has just handed the range over, or
 * will do so soon.
 *
 * Everything except [close] runs on [executor].
 */
internal class LeaderBalancer(
    private val nodeId: String,
    private val voterCount: Int,
    private val replicas: () -> List<Replica>,
    private val locations: RangeLocations,
    private val executor: RaftNodeExecutor,
    private val clock: Clock,
    private val random: Random,
) : AutoCloseable {

    @Volatile
    private var isClosed = false

    private val retryAfter = mutableMapOf<String, Long>()
    private var transfer: Transfer? = null

    /** Call this once, after the replicas have started. */
    fun start() = schedule()

    override fun close() {
        isClosed = true
    }

    /** The random part keeps two nodes from handing their ranges to the same third one in step. */
    private fun schedule() {
        if (!isClosed) executor.schedule(::tick, MIN_INTERVAL_MILLIS + random.nextLong(MIN_INTERVAL_MILLIS), TimeUnit.MILLISECONDS)
    }

    private fun tick() {
        if (isClosed) return

        try {
            if (hasFinishedTransfer()) balance()
        } finally {
            schedule()
        }
    }

    private fun hasFinishedTransfer(): Boolean {
        val last = transfer ?: return true
        if (!last.result.isDone) return false

        transfer = null
        if (last.result.isCompletedExceptionally) {
            logger.info("node {} could not hand range {} to {}", nodeId, last.range, last.target)
            retryAfter[last.target] = clock.millis() + FAILED_TARGET_DELAY_MILLIS
        } else if (!last.result.join()) {
            retryAfter[last.target] = clock.millis() + UNREADY_TARGET_DELAY_MILLIS
        }

        return true
    }

    private fun balance() {
        val ownRanges = replicas().filter { it.isLeading }
        if (ownRanges.isEmpty()) return

        val counts = locations.leaderCounts()
        val ownRangesByVoter = ownRanges.filter { it.committedMembers.voting.size <= voterCount }.flatMap { range -> (range.committedMembers.votingNodeIds - nodeId).map { it to range } }.groupBy({ it.first }, { it.second })
        val otherCounts = ownRangesByVoter.keys.shuffled(random).associateWith { counts[it] ?: 0 }
        val target = leadershipTargets(ownRanges.size, otherCounts)
            .firstOrNull { clock.millis() >= (retryAfter[it] ?: Long.MIN_VALUE) } ?: return

        val candidates = ownRangesByVoter.getValue(target)
        val replica = candidates[random.nextInt(candidates.size)]
        transfer = Transfer(target, replica.range.label, replica.transferLeadershipTo(target))
    }

    /** The result says whether the [target] was ready. */
    private class Transfer(val target: String, val range: String, val result: CompletableFuture<Boolean>)
}

/**
 * The nodes that lead at least two ranges fewer than this one, starting with the fewest. Nodes with the
 * same count keep their order. Moving a range over a gap of one would only swap the counts.
 */
internal fun leadershipTargets(ownCount: Int, otherCounts: Map<String, Int>): List<String> =
    otherCounts.entries.filter { ownCount - it.value >= 2 }.sortedBy { it.value }.map { it.key }
