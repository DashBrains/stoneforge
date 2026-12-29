package com.dashbrains.stoneforge.server

import com.dashbrains.stoneforge.server.admin.proto.AdminGrpc
import com.dashbrains.stoneforge.server.admin.proto.RemoveNodeRequest
import io.grpc.Context
import io.grpc.Status
import io.grpc.StatusRuntimeException
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder
import java.io.PrintStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

private const val USAGE = "Usage: server remove-node <admin host:port> <id>"
private const val KEEP_ALIVE_SECONDS = 10L
private const val KEEP_ALIVE_TIMEOUT_SECONDS = 5L
private const val ANSWER_TIMEOUT_SECONDS = 15L

internal fun runRemoveNode(args: List<String>, stdout: PrintStream, stderr: PrintStream): Int {
    if (args.size != 2) {
        stderr.println(USAGE)
        return 2
    }

    val (admin, nodeId) = args
    val adminAddress = try {
        parseHostPort("admin address", admin)
    } catch (failure: IllegalArgumentException) {
        stderr.println(failure.message?.lineSequence()?.joinToString(" "))
        stderr.println(USAGE)
        return 2
    }
    if (nodeId.isBlank()) {
        stderr.println("the node ID cannot be blank")
        stderr.println(USAGE)
        return 2
    }
    val request = RemoveNodeRequest.newBuilder()
        .setNodeId(nodeId)
        .build()

    stdout.println("Removing $nodeId. Once accepted, the removal continues if this command stops early.")
    try {
        val channel = NettyChannelBuilder.forAddress(adminAddress.hostString, adminAddress.port)
            .usePlaintext()
            .keepAliveTime(KEEP_ALIVE_SECONDS, TimeUnit.SECONDS)
            .keepAliveTimeout(KEEP_ALIVE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .disableRetry()
            .build()
        try {
            val call = Context.current().withCancellation()
            val hasAnswered = AtomicBoolean()
            CompletableFuture.delayedExecutor(ANSWER_TIMEOUT_SECONDS, TimeUnit.SECONDS).execute {
                if (!hasAnswered.get()) call.cancel(TimeoutException())
            }
            call.run {
                AdminGrpc.newBlockingStub(channel).removeNode(request).forEachRemaining {
                    hasAnswered.set(true)
                    if (it.message.isNotEmpty()) stdout.println(it.message)
                }
            }
        } finally {
            channel.shutdownNow()
        }
    } catch (failure: Exception) {
        val message = when {
            failure !is StatusRuntimeException -> failure.message
            failure.status.cause is TimeoutException -> "the server did not answer within $ANSWER_TIMEOUT_SECONDS seconds"
            else -> failure.status.description ?: failure.status.code.name
        }
        val detail = (message ?: "could not confirm removal").lineSequence().joinToString(" ")
        val isRefused = (failure as? StatusRuntimeException)?.status?.code == Status.Code.INVALID_ARGUMENT
        if (isRefused) stderr.println("Removal refused: $detail")
        else stderr.println("Removal not confirmed: $detail. It goes on if the cluster has accepted it. Run the same command again to find out.")
        return 1
    }

    stdout.println("Removal complete.")
    return 0
}
