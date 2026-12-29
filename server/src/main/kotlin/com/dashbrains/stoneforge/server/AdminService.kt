package com.dashbrains.stoneforge.server

import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.server.admin.proto.AdminGrpc
import com.dashbrains.stoneforge.server.admin.proto.RemoveNodeProgress
import com.dashbrains.stoneforge.server.admin.proto.RemoveNodeRequest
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

internal typealias RemoveNode = (String, (String) -> Unit) -> CompletableFuture<Unit>

/** Serves unauthenticated admin calls. Bind this listener to localhost or a private network. */
internal fun serveAdmin(address: InetSocketAddress, remove: RemoveNode): Server =
    NettyServerBuilder.forAddress(InetSocketAddress(address.hostString, address.port))
        .addService(AdminService(remove))
        .permitKeepAliveTime(5, TimeUnit.SECONDS)
        // Notices an operator whose machine is gone, so the server can release the progress stream.
        .keepAliveTime(10, TimeUnit.SECONDS)
        .keepAliveTimeout(5, TimeUnit.SECONDS)
        .build()
        .start()

internal class AdminService(private val remove: RemoveNode) : AdminGrpc.AdminImplBase() {

    override fun removeNode(request: RemoveNodeRequest, responses: StreamObserver<RemoveNodeProgress>) {
        val stream = responses as ServerCallStreamObserver<RemoveNodeProgress>
        if (stream.isCancelled) return

        // gRPC calls the cancellation handler after this request callback returns.
        var pending: CompletableFuture<Unit>? = null
        stream.setOnCancelHandler { pending?.cancel(false) }

        val sends = SynchronizationContext { _, failure ->
            if (!stream.isCancelled) logger.error("could not send removal progress", failure)
        }
        var ended = false

        fun finish(failure: Throwable?) = sends.execute {
            ended = true
            if (!stream.isCancelled) {
                if (failure == null) stream.onCompleted() else stream.onError(status(failure).asRuntimeException())
            }
        }

        fun report(message: String) = sends.execute {
            if (!ended && !stream.isCancelled) stream.onNext(RemoveNodeProgress.newBuilder().setMessage(message).build())
        }

        val result = try {
            remove(request.nodeId, ::report)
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
        val message = cause.message ?: "could not confirm removal"

        return status.withDescription(message)
    }
}
