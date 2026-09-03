package com.dashbrains.stoneforge.clientapi.distributed

import org.slf4j.LoggerFactory
import java.time.Duration
import java.util.concurrent.atomic.AtomicReference

private val logger = LoggerFactory.getLogger("com.dashbrains.stoneforge.clientapi.distributed.HealthMonitor")

enum class HealthState { HEALTHY, DEGRADED }

data class HealthStatus(val state: HealthState, val reason: String? = null)

/**
 * Detects host thread starvation or a blocked callback as a missed heartbeat and
 * surfaces it as degraded health, rather than letting it pass silently — per
 * deployment-models.md: "Host thread starvation or a blocked callback must be visible
 * as degraded health rather than silently causing election storms." This watchdog is
 * deliberately generic (it has no Raft-specific knowledge yet, since Raft itself lands
 * with later ADRs); it is the mechanism later Raft-tick scheduling is expected to
 * report its own liveness through, by calling [heartbeat] each time its tick executor
 * actually runs.
 */
class HealthMonitor(
    private val heartbeatInterval: Duration,
    private val missedHeartbeatThreshold: Int = 2,
) {
    init {
        require(!heartbeatInterval.isNegative && !heartbeatInterval.isZero) {
            "heartbeatInterval must be positive, got $heartbeatInterval"
        }
        require(missedHeartbeatThreshold >= 1) {
            "missedHeartbeatThreshold must be >= 1, got $missedHeartbeatThreshold"
        }
    }

    private val lastHeartbeatNanos = AtomicReference(System.nanoTime())

    fun heartbeat() {
        lastHeartbeatNanos.set(System.nanoTime())
    }

    fun status(): HealthStatus {
        val elapsed = Duration.ofNanos(System.nanoTime() - lastHeartbeatNanos.get())
        val allowed = heartbeatInterval.multipliedBy(missedHeartbeatThreshold.toLong())
        if (elapsed > allowed) {
            val degraded = HealthStatus(
                HealthState.DEGRADED,
                "no heartbeat for $elapsed (expected at least every $heartbeatInterval)",
            )
            logger.warn("health degraded: {}", degraded.reason)
            return degraded
        }
        return HealthStatus(HealthState.HEALTHY)
    }
}
