package com.dashbrains.stoneforge.server

import com.dashbrains.stoneforge.server.admin.proto.AdminGrpc
import com.dashbrains.stoneforge.server.admin.proto.ReplaceNodeRequest
import io.grpc.StatusRuntimeException
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder
import java.io.PrintStream
import java.util.concurrent.TimeUnit

private const val USAGE = "Usage: server replace-node <admin host:port> <dead id> <new id> <new host:port>"
private const val KEEP_ALIVE_SECONDS = 10L
private const val KEEP_ALIVE_TIMEOUT_SECONDS = 5L

internal fun runReplaceNode(args: List<String>, stdout: PrintStream, stderr: PrintStream): Int {
    if (args.size != 4) {
        stderr.println(USAGE)
        return 2
    }

    val (admin, deadId, newId, address) = args
    val adminAddress = try {
        parseHostPort("new address", address)
        parseHostPort("admin address", admin)
    } catch (failure: IllegalArgumentException) {
        stderr.println(failure.message?.lineSequence()?.joinToString(" "))
        stderr.println(USAGE)
        return 2
    }
    val request = ReplaceNodeRequest.newBuilder()
        .setDeadNodeId(deadId)
        .setNewNodeId(newId)
        .setNewAddress(address)
        .build()

    stdout.println("Replacing $deadId with $newId. If this command stops early, run it again to continue.")
    try {
        val channel = NettyChannelBuilder.forAddress(adminAddress.hostString, adminAddress.port)
            .usePlaintext()
            .keepAliveTime(KEEP_ALIVE_SECONDS, TimeUnit.SECONDS)
            .keepAliveTimeout(KEEP_ALIVE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .disableRetry()
            .build()
        try {
            AdminGrpc.newBlockingStub(channel).replaceNode(request).forEachRemaining { stdout.println(it.message) }
        } finally {
            channel.shutdownNow()
        }
    } catch (failure: Exception) {
        val message = if (failure is StatusRuntimeException) failure.status.description ?: failure.status.code.name else failure.message
        val detail = (message ?: "the replacement could not continue").lineSequence().joinToString(" ")
        stderr.println("Replacement failed: $detail")
        return 1
    }

    stdout.println("Replacement complete.")
    return 0
}
