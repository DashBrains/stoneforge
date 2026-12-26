package com.dashbrains.stoneforge.benchmark

import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.math.ceil

/** The calls of one client. */
internal class Samples {
    private var nanos = LongArray(1_024)
    private var count = 0
    var inTime = 0
        private set
    var failed = 0
        private set

    fun add(latencyNanos: Long, succeeded: Boolean, isInTime: Boolean) {
        if (!succeeded) {
            failed++
            return
        }

        if (count == nanos.size) nanos = nanos.copyOf(count * 2)
        nanos[count++] = latencyNanos
        if (isInTime) inTime++
    }

    fun latencies(): LongArray = nanos.copyOf(count)
}

/** What all clients saw. The speed and the latencies cover only calls that succeeded. */
internal class LoadResult(samples: List<Samples>, duration: Duration) {
    private val sortedNanos = samples.flatMap { it.latencies().asList() }.toLongArray().apply { sort() }
    val failed = samples.sumOf { it.failed }
    val callsPerSecond = samples.sumOf { it.inTime } * TimeUnit.SECONDS.toNanos(1).toDouble() / duration.toNanos()

    /** The time in which [share] of all calls were done, such as 0.99. Not a number if no call succeeded. */
    fun latencyMillis(share: Double): Double {
        if (sortedNanos.isEmpty()) return Double.NaN

        val rank = ceil(share * sortedNanos.size).toInt().coerceAtLeast(1)

        return sortedNanos[rank - 1] / TimeUnit.MILLISECONDS.toNanos(1).toDouble()
    }
}
