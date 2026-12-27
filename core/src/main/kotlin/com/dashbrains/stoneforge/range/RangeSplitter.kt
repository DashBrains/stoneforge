package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.raft.CallTime
import com.dashbrains.stoneforge.raft.Replica
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.OutsideRangeException
import io.microraft.executor.RaftNodeExecutor
import org.rocksdb.RocksDBException
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

private const val CHECK_SECONDS = 1L

/** A search can read much data. If it leads to no split, the wait before the next one doubles each time. */
private val SHORTEST_PAUSE = Duration.ofSeconds(30)
private val LONGEST_PAUSE = Duration.ofHours(1)

private val logger = LoggerFactory.getLogger(RangeSplitter::class.java)

/**
 * Splits the ranges that this node leads once they grow too large, one at a time. A split that fails
 * does no harm, because a later check finds the range as large as before.
 *
 * Everything runs on [executor], which must end before the database closes.
 */
internal class RangeSplitter(
    private val maxRangeBytes: Long,
    private val replicas: NodeReplicas,
    private val executor: RaftNodeExecutor,
    private val clock: Clock,
    private val estimate: (KeyRange) -> Long,
    /** Returns `null` if it gave up because its second argument no longer held. */
    private val findSplit: (KeyRange, () -> Boolean) -> SplitChoice?,
    private val split: (Replica, Bytes) -> CompletableFuture<Unit> = { replica, key -> replica.split(key, CallTime()) },
) {
    private var inFlight: CompletableFuture<Unit>? = null

    /** The first key of the range that was checked last. The next check starts behind it, so that every range gets its turn. */
    private var lastChecked: Bytes? = null

    /** By range, the last search if it led to no split. */
    private val fruitless = mutableMapOf<Long, FruitlessSearch>()

    fun start() = executor.schedule(::tick, CHECK_SECONDS, TimeUnit.SECONDS)

    private fun tick() {
        if (replicas.isStopping) return

        try {
            if (inFlight?.isDone != false) searchOneRange()
        } finally {
            start()
        }
    }

    private fun searchOneRange() {
        val all = replicas.all
        val next = lastChecked?.let { last -> all.indexOfFirst { it.range.start > last } }?.coerceAtLeast(0) ?: 0

        for (replica in all.drop(next) + all.take(next)) {
            if (replicas.isStopping) return

            lastChecked = replica.range.start
            if (isDue(replica)) return search(replica)
        }
    }

    private fun isDue(replica: Replica): Boolean {
        val last = fruitless[replica.range.id]
        val isPaused = last != null && last.range == replica.range && (last.index == replica.appliedIndex || clock.instant() < last.retryAt)

        return !isPaused && replica.isLeading && estimate(replica.range) > maxRangeBytes
    }

    private fun search(replica: Replica) {
        val range = replica.range
        val index = replica.appliedIndex
        val isCurrent = { !replicas.isStopping && replica.isLeading && replica.range == range }

        val choice = try {
            findSplit(range, isCurrent) ?: return
        } catch (failure: RocksDBException) {
            logger.error("could not read range {} to split it", range.label, failure)
            return pause(range, index = null, isTooLarge = false)
        }
        if (!isCurrent()) return

        if (choice is SplitChoice.At) {
            inFlight = split(replica, choice.key).whenComplete { _, failure -> logUnexpected(range, failure) }
        } else {
            pause(range, index, isTooLarge = choice == SplitChoice.NoPlace)
        }
    }

    /** The next search also waits until the range has applied more than [index], if there is one. */
    private fun pause(range: KeyRange, index: Long?, isTooLarge: Boolean) {
        val last = fruitless[range.id]?.takeIf { it.range == range }
        val pause = last?.pause?.multipliedBy(2)?.coerceAtMost(LONGEST_PAUSE) ?: SHORTEST_PAUSE
        if (isTooLarge && last?.isTooLarge != true) {
            logger.warn("range {} takes more than {} bytes, but its key groups leave no place to split it", range.label, maxRangeBytes)
        }

        fruitless[range.id] = FruitlessSearch(range, index, pause, retryAt = clock.instant() + pause, isTooLarge)
    }

    private fun logUnexpected(range: KeyRange, failure: Throwable?) {
        if (failure == null || failure is StoreException || failure is OutsideRangeException) return

        logger.error("could not split range {}", range.label, failure)
    }

    private class FruitlessSearch(val range: KeyRange, val index: Long?, val pause: Duration, val retryAt: Instant, val isTooLarge: Boolean)
}
