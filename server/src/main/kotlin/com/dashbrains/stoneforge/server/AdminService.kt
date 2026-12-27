package com.dashbrains.stoneforge.server

import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.server.admin.proto.AdminGrpc
import com.dashbrains.stoneforge.server.admin.proto.ReplaceNodeProgress
import com.dashbrains.stoneforge.server.admin.proto.ReplaceNodeRequest
import io.grpc.Server
import io.grpc.Status
import io.grpc.SynchronizationContext
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder
import io.grpc.stub.ServerCallStreamObserver
import io.grpc.stub.StreamObserver
import org.slf4j.LoggerFactory
import java.net.InetSocketAddress
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.TimeUnit

private val logger = LoggerFactory.getLogger(AdminService::class.java)

internal typealias ReplaceNode = (String, String, InetSocketAddress, (String) -> Unit) -> CompletableFuture<Unit>

/** Serves unauthenticated admin calls. Bind this listener to localhost or a private network. */
internal fun serveAdmin(address: InetSocketAddress, replace: ReplaceNode): Server =
    NettyServerBuilder.forAddress(InetSocketAddress(address.hostString, address.port))
        .addService(AdminService(replace))
        .permitKeepAliveTime(5, TimeUnit.SECONDS)
        // Notices an operator whose machine is gone, because the replacement goes on as long as someone waits for it.
        .keepAliveTime(10, TimeUnit.SECONDS)
        .keepAliveTimeout(5, TimeUnit.SECONDS)
        .build()
        .start()

internal class AdminService(private val replace: ReplaceNode) : AdminGrpc.AdminImplBase() {

    override fun replaceNode(request: ReplaceNodeRequest, responses: StreamObserver<ReplaceNodeProgress>) {
        val stream = responses as ServerCallStreamObserver<ReplaceNodeProgress>
        if (stream.isCancelled) return

        // gRPC calls the cancellation handler after this request callback returns.
        var pending: CompletableFuture<Unit>? = null
        stream.setOnCancelHandler { pending?.cancel(false) }

        val sends = SynchronizationContext { _, failure ->
            if (!stream.isCancelled) logger.error("could not send replacement progress", failure)
        }
        var ended = false

        fun finish(failure: Throwable?) = sends.execute {
            ended = true
            if (!stream.isCancelled) {
                if (failure == null) stream.onCompleted() else stream.onError(status(failure).asRuntimeException())
            }
        }

        fun report(message: String) = sends.execute {
            if (!ended && !stream.isCancelled) stream.onNext(ReplaceNodeProgress.newBuilder().setMessage(message).build())
        }

        val result = try {
            replace(request.deadNodeId, request.newNodeId, parseHostPort("new address", request.newAddress), ::report)
        } catch (failure: Exception) {
            finish(failure)
            return
        }

        // The command would otherwise not know whether a server is there until the first step.
        if (!result.isDone) report("")
        pending = result
        if (stream.isCancelled) result.cancel(false)
        result.whenComplete { _, failure -> finish(failure) }
    }

    private fun status(failure: Throwable): Status {
        val cause = if (failure is CompletionException) failure.cause ?: failure else failure
        val status = when (cause) {
            is IllegalArgumentException -> Status.INVALID_ARGUMENT
            is StoreException.Unavailable, is CancellationException -> Status.UNAVAILABLE
            else -> Status.FAILED_PRECONDITION
        }
        val message = cause.message ?: "the replacement could not continue"

        return status.withDescription(message)
    }
}
