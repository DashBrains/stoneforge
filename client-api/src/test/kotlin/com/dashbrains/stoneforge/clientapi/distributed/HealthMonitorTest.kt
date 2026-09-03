package com.dashbrains.stoneforge.clientapi.distributed

import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class HealthMonitorTest {

    @Test
    fun `rejects a non-positive heartbeat interval`() {
        assertFailsWith<IllegalArgumentException> { HealthMonitor(heartbeatInterval = Duration.ZERO) }
        assertFailsWith<IllegalArgumentException> { HealthMonitor(heartbeatInterval = Duration.ofMillis(-1)) }
    }

    @Test
    fun `rejects a non-positive missed-heartbeat threshold`() {
        assertFailsWith<IllegalArgumentException> {
            HealthMonitor(heartbeatInterval = Duration.ofMillis(50), missedHeartbeatThreshold = 0)
        }
        assertFailsWith<IllegalArgumentException> {
            HealthMonitor(heartbeatInterval = Duration.ofMillis(50), missedHeartbeatThreshold = -1)
        }
    }

    @Test
    fun `stays healthy while heartbeats arrive on schedule`() {
        val monitor = HealthMonitor(heartbeatInterval = Duration.ofMillis(50), missedHeartbeatThreshold = 2)
        monitor.heartbeat()
        assertEquals(HealthState.HEALTHY, monitor.status().state)
    }

    @Test
    fun `detects real host thread starvation as degraded health, then recovers once the thread frees up`() {
        val monitor = HealthMonitor(heartbeatInterval = Duration.ofMillis(20), missedHeartbeatThreshold = 2)
        val executor = Executors.newFixedThreadPool(1)
        try {
            // Simulate a single-threaded budget starved by a blocked host callback: the
            // only thread is occupied indefinitely, so a heartbeat task queued behind it
            // can never run while the block holds.
            val blocker = CountDownLatch(1)
            executor.submit { blocker.await() }
            executor.submit { monitor.heartbeat() }

            Thread.sleep(200) // several heartbeat intervals pass with no heartbeat delivered
            val degraded = monitor.status()
            assertEquals(HealthState.DEGRADED, degraded.state)
            assertNotNull(degraded.reason)

            blocker.countDown() // release the blocker so the queued heartbeat can finally run

            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            var recovered = monitor.status()
            while (recovered.state != HealthState.HEALTHY && System.nanoTime() < deadline) {
                Thread.sleep(10)
                recovered = monitor.status()
            }
            assertEquals(HealthState.HEALTHY, recovered.state)
        } finally {
            executor.shutdownNow()
        }
    }
}
