package com.dashbrains.stoneforge.server

import com.dashbrains.stoneforge.StoneforgeNode
import com.dashbrains.stoneforge.network.MAX_MESSAGE_BYTES
import io.grpc.Server
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import java.net.InetSocketAddress
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

private val logger = LoggerFactory.getLogger("com.dashbrains.stoneforge.server.Server")

private const val CLIENT_STOP_SECONDS = 5L

/** Runs one node and serves clients until the process is told to stop or the node fails. */
fun main(args: Array<String>) {
    try {
        run(ServerConfig.load(configPath(args)))
    } catch (failure: Exception) {
        // Threads of a half-started server could keep the process alive.
        logger.error("server did not start", failure)
        exitProcess(1)
    }
}

private fun run(config: ServerConfig) {
    MDC.put("nodeId", config.node.nodeId)

    val node = StoneforgeNode.start(config.node)
    val clients = try {
        serveClients(config.clientAddress, node)
    } catch (failure: Exception) {
        node.close()
        throw failure
    }

    // The JVM exits once its shutdown hooks return, so the hook itself has to close the database.
    Runtime.getRuntime().addShutdownHook(
        Thread({
            MDC.put("nodeId", config.node.nodeId)
            stop(clients, node)
        }, "stoneforge-shutdown"),
    )
    logger.info("server ready, dataDir={}, clientAddress={}", config.node.dataDirectory, config.clientAddress)

    // During a normal shutdown, exitProcess blocks until the hook is done and keeps the first exit code.
    node.stopped.join()
    exitProcess(1)
}

private fun serveClients(address: InetSocketAddress, node: StoneforgeNode): Server =
    NettyServerBuilder.forAddress(InetSocketAddress(address.hostString, address.port))
        .addService(StoreService(node))
        .maxInboundMessageSize(MAX_MESSAGE_BYTES)
        .build()
        .start()

private fun stop(clients: Server, node: StoneforgeNode) {
    try {
        // Calls that already run get a few seconds to finish.
        if (!clients.shutdown().awaitTermination(CLIENT_STOP_SECONDS, TimeUnit.SECONDS)) clients.shutdownNow()

        node.close()
        logger.info("server stopped")
    } catch (failure: Exception) {
        logger.error("server did not stop cleanly", failure)
    }
}

private fun configPath(args: Array<String>): Path {
    val path = args.firstOrNull()
        ?: System.getenv("STONEFORGE_CONFIG")
        ?: throw IllegalArgumentException("pass a config file path as the first argument or set STONEFORGE_CONFIG")

    return Path.of(path)
}
