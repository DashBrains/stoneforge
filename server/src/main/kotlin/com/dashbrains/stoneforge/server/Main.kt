package com.dashbrains.stoneforge.server

import com.dashbrains.stoneforge.storage.NodeDatabase
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import java.nio.file.Path
import java.util.concurrent.CountDownLatch

private val logger = LoggerFactory.getLogger("com.dashbrains.stoneforge.server.Server")

/** Opens the node's database and holds it until the process is told to stop. It serves no requests yet. */
fun main(args: Array<String>) {
    val config = NodeConfig.load(configPath(args))
    MDC.put("nodeId", config.nodeId)

    val database = NodeDatabase.open(config.dataDir.resolve("db"))
    val stopped = CountDownLatch(1)

    // The JVM exits once its shutdown hooks return, so the hook itself has to close the database.
    Runtime.getRuntime().addShutdownHook(
        Thread({
            MDC.put("nodeId", config.nodeId)
            try {
                database.close()
                logger.info("server stopped")
            } catch (failure: Exception) {
                logger.error("server did not stop cleanly", failure)
            } finally {
                stopped.countDown()
            }
        }, "stoneforge-shutdown"),
    )

    logger.info("server ready, dataDir={}", config.dataDir)
    stopped.await()
}

private fun configPath(args: Array<String>): Path {
    val path = args.firstOrNull()
        ?: System.getenv("STONEFORGE_CONFIG")
        ?: error("pass a config file path as the first argument or set STONEFORGE_CONFIG")

    return Path.of(path)
}
