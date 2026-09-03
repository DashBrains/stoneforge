package com.dashbrains.stoneforge.standalone

import com.dashbrains.stoneforge.observability.LogContext
import org.slf4j.LoggerFactory
import java.util.concurrent.CountDownLatch

private val logger = LoggerFactory.getLogger("com.dashbrains.stoneforge.standalone.Node")

/**
 * Standalone-node entrypoint (ADR 0001): hosts the client API, administration plane,
 * router, internal transport, and range replicas in one executable. At this skeleton
 * stage there is no distributed behavior to wire in yet — client-api, admin-plane,
 * routing, range-replica, consensus-adapter, storage-engine, and internal-transport
 * are all on this process's classpath (see build.gradle.kts) but remain the empty
 * marker interfaces T0001-01 defined; their real construction lands with T0002
 * onward. This entrypoint's job right now is the process lifecycle every later task
 * builds inside: config loading, exclusive data-directory ownership, structured
 * startup/shutdown logging, and a clean exit on signal.
 */
fun main(args: Array<String>) {
    val configPath = resolveConfigPath(args)
    val config = NodeConfig.load(configPath)

    LogContext.withContext(LogContext.NODE_ID to config.nodeId) {
        logger.info("starting standalone node, dataDir={}", config.dataDir)
        val dataDirectoryLock = DataDirectoryLock.acquire(config.dataDir)

        val components = NodeComponents.wire()
        logger.info(
            "wired node components: clientApi={}, adminPlane={}, router={}, replica={}, " +
                "consensusAdapter={}, storageEngine={}, internalTransport={}",
            components.clientApi::class.simpleName,
            components.adminPlane::class.simpleName,
            components.router::class.simpleName,
            components.replica::class.simpleName,
            components.consensusAdapter::class.simpleName,
            components.storageEngine::class.simpleName,
            components.internalTransport::class.simpleName,
        )

        // The shutdown hook thread must perform the actual cleanup itself, not merely
        // signal another thread and return: the JVM halts as soon as every registered
        // shutdown hook *returns*, without waiting for any other thread (including
        // main()) to keep running afterward. A hook that only counted down a latch
        // and left cleanup to main() would race the JVM's own exit and could skip the
        // lock release and final log line entirely.
        val shutdownComplete = CountDownLatch(1)
        Runtime.getRuntime().addShutdownHook(
            Thread({
                try {
                    LogContext.withContext(LogContext.NODE_ID to config.nodeId) {
                        logger.info("shutdown signal received, draining")
                        dataDirectoryLock.close()
                        logger.info("standalone node stopped cleanly")
                    }
                } catch (e: Exception) {
                    // Cleanup must never silently disappear: without this catch, an
                    // exception here (e.g. lock release failure) would abort the hook
                    // thread before countDown() below runs and before any log line
                    // records that shutdown did not complete cleanly.
                    logger.error("standalone node shutdown did not complete cleanly", e)
                } finally {
                    shutdownComplete.countDown()
                }
            }, "stoneforge-shutdown"),
        )

        logger.info("standalone node ready")
        shutdownComplete.await()
    }
}

private fun resolveConfigPath(args: Array<String>): java.nio.file.Path {
    val raw = args.firstOrNull() ?: System.getenv("STONEFORGE_CONFIG")
        ?: error(
            "no configuration source: pass a config file path as the first argument " +
                "or set the STONEFORGE_CONFIG environment variable",
        )
    return java.nio.file.Path.of(raw)
}
