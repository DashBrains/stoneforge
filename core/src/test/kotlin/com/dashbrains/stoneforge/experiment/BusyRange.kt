package com.dashbrains.stoneforge.experiment

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.raft.Replica
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.ceil

/** Each of 100 writers waits for its last write before issuing the next. */
internal fun busyRange(replica: Replica): String {
    val value = Bytes.of(ByteArray(128) { 1 })
    val ready = CountDownLatch(100)
    val begin = CountDownLatch(1)
    val observations = Array(100) { ArrayList<Long>() }
    val failures = Array(100) { 0 }
    var start = 0L
    val duration = TimeUnit.SECONDS.toNanos(5)
    val warmup = TimeUnit.SECONDS.toNanos(2)
    val writers = List(100) { index ->
        Thread.startVirtualThread {
            val key = Bytes.ofUtf8("writer-$index")
            ready.countDown()
            begin.await()
            do {
                val before = System.nanoTime()
                try {
                    check(replica.put(key, value).get(12, TimeUnit.SECONDS) == WriteResult.Applied)
                    val after = System.nanoTime()
                    if (after in (start + warmup)..(start + warmup + duration)) {
                        observations[index].add(after - before)
                    }
                } catch (failure: Exception) {
                    failures[index]++
                }
            } while (System.nanoTime() < start + warmup + duration)
        }
    }
    ready.await()
    start = System.nanoTime()
    begin.countDown()
    writers.forEach { it.join() }

    val latencies = observations.flatMap { it }.sorted()
    fun millis(p: Double): Double = if (latencies.isEmpty()) 0.0 else {
        latencies[ceil(latencies.size * p).toInt() - 1] / 1e6
    }
    return listOf(latencies.size, failures.sum(), latencies.size / 5.0, millis(0.50), millis(0.95), millis(0.99))
        .joinToString(" ")
}
