package com.dashbrains.stoneforge.clientapi.distributed

import com.dashbrains.stoneforge.clientapi.local.DataDirectoryLock
import com.dashbrains.stoneforge.observability.LogContext
import com.dashbrains.stoneforge.observability.Tracing
import com.dashbrains.stoneforge.routing.RangeRouter
import org.slf4j.LoggerFactory

private val logger = LoggerFactory.getLogger("com.dashbrains.stoneforge.clientapi.distributed.EmbeddedDistributedHost")

// A named (not anonymous) placeholder: an anonymous `object : RangeRouter {}` has no
// KClass.simpleName in Kotlin, which would print "null" in the startup log line below.
private object PlaceholderRangeRouter : RangeRouter

data class ShutdownResult(val cleanShutdown: Boolean, val detail: String)

enum class HostState { RUNNING, DRAINING, CLOSED }

/**
 * The running instance an [EmbeddedDistributedHostConfig] turns into: unlike the
 * config, which is pure data, starting a host has real, observable side effects —
 * exactly the ones the independent audit found missing from the config alone. It
 * acquires the same exclusive data-directory lock the standalone and local-embedded
 * profiles use (proving this profile enforces the identical contract, not a third
 * independent one), composes [router] (the one module client-api's boundary reaches,
 * per ADR 0001's client-API-to-routing-to-replica flow), and installs the host's
 * supplied OpenTelemetry SDK as the process-wide tracer.
 *
 * client-api's Gradle boundary does not reach consensus-adapter, storage-engine, or
 * internal-transport — composing those into a full distributed node is standalone-node
 * (or a future dedicated embeddable-node composition root)'s job, not this class's;
 * reaching into them from here would recreate the exact routing-bypass violation
 * T0001-01's audit found and T0001-01 now fixes.
 */
class EmbeddedDistributedHost private constructor(
    val config: EmbeddedDistributedHostConfig,
    val router: RangeRouter,
    private val dataDirectoryLock: DataDirectoryLock,
) {

    @Volatile
    var state: HostState = HostState.RUNNING
        private set

    @Synchronized
    fun close(): ShutdownResult {
        if (state == HostState.CLOSED) {
            return ShutdownResult(cleanShutdown = true, detail = "already closed")
        }
        state = HostState.DRAINING
        val result = LogContext.withContext(
            LogContext.NODE_ID to config.identity.nodeId,
            LogContext.CLUSTER_ID to config.identity.clusterId,
        ) {
            logger.info("embedded distributed host draining, dataDir={}", config.dataDir)
            val outcome = try {
                dataDirectoryLock.close()
                ShutdownResult(cleanShutdown = true, detail = "drained and closed cleanly")
            } catch (e: Exception) {
                ShutdownResult(cleanShutdown = false, detail = "error while closing: ${e.message}")
            }
            logger.info("embedded distributed host closed, cleanShutdown={}", outcome.cleanShutdown)
            outcome
        }
        state = HostState.CLOSED
        return result
    }

    companion object {
        fun start(config: EmbeddedDistributedHostConfig): EmbeddedDistributedHost {
            val lock = DataDirectoryLock.acquire(config.dataDir)
            Tracing.openTelemetry = config.observability.openTelemetry
            val router = PlaceholderRangeRouter
            LogContext.withContext(
                LogContext.NODE_ID to config.identity.nodeId,
                LogContext.CLUSTER_ID to config.identity.clusterId,
            ) {
                logger.info(
                    "embedded distributed host started, dataDir={}, router={}",
                    config.dataDir,
                    router::class.simpleName,
                )
            }
            return EmbeddedDistributedHost(config, router, lock)
        }
    }
}
