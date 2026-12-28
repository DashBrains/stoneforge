package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.storage.KeyRange
import io.microraft.executor.RaftNodeExecutor
import org.rocksdb.RocksDBException
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs

private const val CHECK_SECONDS = 1L

/** How many checks pass before a range is measured again. */
private const val CHECKS_PER_ROUND = 10
private const val SMALLEST_STEP_BYTES = 1024 * 1024L

private val logger = LoggerFactory.getLogger(RangeSizes::class.java)

/**
 * Knows about how large the ranges of this node are, for the reports to the other nodes. It measures each range every ten seconds and
 * spreads this work, because a node can have thousands of ranges. A range that is new or was cut comes first.
 *
 * Any thread may [get] a size. Everything else runs on [executor], which must end before the database closes.
 */
internal class RangeSizes(
    /** The ranges with data on this node. */
    private val ranges: () -> List<KeyRange>,
    private val estimate: (KeyRange) -> Long,
    private val executor: RaftNodeExecutor,
) : AutoCloseable {

    private val measured = ConcurrentHashMap<Long, Measurement>()
    private var checkCount = 0L

    @Volatile
    private var isClosed = false

    fun start() = executor.schedule(::check, CHECK_SECONDS, TimeUnit.SECONDS)

    override fun close() {
        isClosed = true
    }

    /** Returns `null` if the range was not measured since it got these ends. The internal range is always tiny. */
    operator fun get(range: KeyRange): Long? = if (range.isCluster) 0 else measured[range.id]?.takeIf { it.range == range }?.bytes

    private fun check() {
        if (isClosed) return

        try {
            measureSome()
        } finally {
            start()
        }
    }

    private fun measureSome() {
        checkCount++
        val current = ranges()
        measured.keys.retainAll(current.mapTo(mutableSetOf()) { it.id })

        val lastChecks = current.associateWith { range -> measured[range.id]?.takeIf { it.range == range }?.check ?: Long.MIN_VALUE }
        val due = current.filter { lastChecks.getValue(it) <= checkCount - CHECKS_PER_ROUND }.sortedBy(lastChecks::getValue)
        for (range in due.take(current.size / CHECKS_PER_ROUND + 1)) measure(range)
    }

    private fun measure(range: KeyRange) {
        try {
            val last = measured[range.id]?.takeIf { it.range == range }?.bytes
            measured[range.id] = Measurement(range, steadySize(estimate(range), last), checkCount)
        } catch (failure: RocksDBException) {
            logger.warn("could not measure range {}", range.label, failure)
        }
    }

    private class Measurement(val range: KeyRange, val bytes: Long, val check: Long)
}

/**
 * Keeps the [last] size until the range differs from it by a whole step. One byte more or less at the border between two rounded sizes
 * could otherwise send ranges back and forth.
 */
internal fun steadySize(bytes: Long, last: Long?): Long = if (last != null && abs(bytes - last) < stepOf(last)) last else coarseSize(bytes)

/** Rounds to about a tenth of the size, so that ordinary writes seldom change it. Each change is a report to every other node. */
internal fun coarseSize(bytes: Long): Long {
    val step = stepOf(bytes)

    return (bytes + step / 2) / step * step
}

private fun stepOf(bytes: Long): Long = maxOf(SMALLEST_STEP_BYTES, bytes.takeHighestOneBit() / 8)
