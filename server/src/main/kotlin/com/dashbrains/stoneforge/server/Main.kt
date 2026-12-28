package com.dashbrains.stoneforge.server

import com.dashbrains.stoneforge.StoneforgeNode
import com.dashbrains.stoneforge.client.proto.StoreGrpc
import com.dashbrains.stoneforge.network.MAX_MESSAGE_BYTES
import io.grpc.Metadata
import io.grpc.Server
import io.grpc.ServerCall
import io.grpc.ServerCallExecutorSupplier
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import java.net.InetSocketAddress
import java.nio.file.Path
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

private val logger = LoggerFactory.getLogger("com.dashbrains.stoneforge.server.Server")

private const val CLIENT_STOP_SECONDS = 5L

/** Runs a server or asks a running server to replace a node. */
fun main(args: Array<String>) {
    if (args.firstOrNull() == "replace-node") exitProcess(runReplaceNode(args.drop(1), System.out, System.err))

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
    val (clients, admin) = try {
        startListeners(config, node)
    } catch (failure: Exception) {
        try {
            node.close()
        } catch (closeFailure: Exception) {
            failure.addSuppressed(closeFailure)
        }
        throw failure
    }

    // The JVM exits once its shutdown hooks return, so the hook itself has to close the database.
    Runtime.getRuntime().addShutdownHook(
        Thread({
            MDC.put("nodeId", config.node.nodeId)
            stop(clients, admin, node)
        }, "stoneforge-shutdown"),
    )
    logger.info("server ready, dataDir={}, clientAddress={}", config.node.dataDirectory, config.clientAddress)

    // During a normal shutdown, exitProcess blocks until the hook is done and keeps the first exit code.
    node.stopped.join()
    exitProcess(1)
}

private fun startListeners(config: ServerConfig, node: StoneforgeNode): Pair<Server, Server?> {
    val clients = serveClients(config.clientAddress, node)
    val admin = try {
        config.adminAddress?.let { serveAdmin(it, node::replaceNode) }
    } catch (failure: Exception) {
        clients.shutdownNow()
        throw failure
    }

    return clients to admin
}

private fun serveClients(address: InetSocketAddress, node: StoneforgeNode): Server =
    NettyServerBuilder.forAddress(InetSocketAddress(address.hostString, address.port))
        .addService(StoreService(node))
        .callExecutor(WritesOnNetworkThread)
        .maxInboundMessageSize(MAX_MESSAGE_BYTES)
        .build()
        .start()

/**
 * Handles writes on the thread that received them, because the node only queues them there. Other calls can
 * read from the disk, so they keep the threads that gRPC gives them.
 */
private object WritesOnNetworkThread : ServerCallExecutorSupplier {
    override fun <Q, R> getExecutor(call: ServerCall<Q, R>, metadata: Metadata): Executor? =
        if (call.methodDescriptor.fullMethodName == StoreGrpc.getWriteMethod().fullMethodName) DIRECT else null
}

private val DIRECT = Executor(Runnable::run)

private fun stop(clients: Server, admin: Server?, node: StoneforgeNode) {
    try {
        try {
            admin?.shutdownNow()
            // Client calls that already run get a few seconds to finish.
            if (!clients.shutdown().awaitTermination(CLIENT_STOP_SECONDS, TimeUnit.SECONDS)) clients.shutdownNow()
        } finally {
            node.close()
        }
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
