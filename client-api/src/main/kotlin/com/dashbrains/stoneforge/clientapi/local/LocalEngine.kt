package com.dashbrains.stoneforge.clientapi.local

import com.dashbrains.stoneforge.observability.LogContext
import org.slf4j.LoggerFactory
import java.nio.file.Path

private val logger = LoggerFactory.getLogger("com.dashbrains.stoneforge.clientapi.local.LocalEngine")

/** Configuration for a local-embedded engine instance. */
data class LocalEngineConfig(val nodeId: String, val dataDir: Path)

enum class EngineState { RUNNING, DRAINING, CLOSED }

/**
 * Local-embedded profile's availability signal (deployment models' "Local embedded"
 * row): one process and storage device, no quorum fault tolerance. Exposed as an API
 * value an embedding host can check programmatically, not only documented in prose.
 */
data class AvailabilityStatus(
    val quorumFaultTolerant: Boolean,
    val description: String,
)

data class ShutdownResult(val cleanShutdown: Boolean, val detail: String)

/**
 * In-process, single-node engine per ADR 0001's local-embedded deployment profile: no
 * networking, no quorum availability, and an exclusive data-directory lock — the
 * "no distributed guarantees" packaging profile. At this foundational stage it owns
 * lifecycle only (start/close, locking, draining); it wires no real storage, routing,
 * or replica behavior yet, which lands with T0002 onward as those modules gain real
 * implementations behind their T0001-01 marker interfaces.
 */
class LocalEngine private constructor(
    val config: LocalEngineConfig,
    private val dataDirectoryLock: DataDirectoryLock,
) {

    @Volatile
    var state: EngineState = EngineState.RUNNING
        private set

    fun availability(): AvailabilityStatus = AvailabilityStatus(
        quorumFaultTolerant = false,
        description = "local embedded profile: one process and storage device, no quorum fault tolerance",
    )

    /**
     * Stops admission, drains to this stage's documented boundary — there is no
     * in-flight request tracking yet at the foundational stage, so the boundary is
     * simply "no further work is admitted from this call onward" — releases the
     * data-directory lock, and reports whether shutdown completed cleanly. Idempotent:
     * closing an already-closed engine reports success without repeating any work.
     */
    @Synchronized
    fun close(): ShutdownResult {
        if (state == EngineState.CLOSED) {
            return ShutdownResult(cleanShutdown = true, detail = "already closed")
        }
        state = EngineState.DRAINING
        val result = LogContext.withContext(LogContext.NODE_ID to config.nodeId) {
            logger.info("local engine draining, dataDir={}", config.dataDir)
            val outcome = try {
                dataDirectoryLock.close()
                ShutdownResult(cleanShutdown = true, detail = "drained and closed cleanly")
            } catch (e: Exception) {
                ShutdownResult(cleanShutdown = false, detail = "error while closing: ${e.message}")
            }
            logger.info("local engine closed, cleanShutdown={}", outcome.cleanShutdown)
            outcome
        }
        state = EngineState.CLOSED
        return result
    }

    companion object {
        fun start(config: LocalEngineConfig): LocalEngine {
            val lock = DataDirectoryLock.acquire(config.dataDir)
            LogContext.withContext(LogContext.NODE_ID to config.nodeId) {
                logger.info("local engine started, dataDir={}", config.dataDir)
            }
            return LocalEngine(config, lock)
        }
    }
}
