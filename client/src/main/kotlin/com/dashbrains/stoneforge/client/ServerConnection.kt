package com.dashbrains.stoneforge.client

import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.client.proto.StoreGrpc
import com.dashbrains.stoneforge.network.MAX_MESSAGE_BYTES
import io.grpc.ConnectivityState
import io.grpc.Context
import io.grpc.ManagedChannel
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder
import java.net.InetSocketAddress
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

private const val RECONNECT_SECONDS = 1L

/** A connection to one server that reconnects by itself. */
internal class ServerConnection(address: InetSocketAddress, timer: ScheduledExecutorService) : AutoCloseable {

    private val channel: ManagedChannel = NettyChannelBuilder.forAddress(address.hostString, address.port)
        .usePlaintext()
        .maxInboundMessageSize(MAX_MESSAGE_BYTES)
        .build()
    private val stub = StoreGrpc.newFutureStub(channel)
    private var lastReconnect = System.nanoTime()

    val reads = Consistency.entries.associateWith { consistency ->
        ReadBatcher(consistency, timer) { request, deadline ->
            // A batch uses its own deadline. A caller's gRPC context can cancel unrelated reads.
            Context.ROOT.call { openStub()?.withDeadline(deadline)?.getMany(request) }
        }
    }

    /** Returns `null` while there is no connection, and starts to connect. */
    fun openStub(): StoreGrpc.StoreFutureStub? {
        val state = channel.getState(true)
        if (state == ConnectivityState.TRANSIENT_FAILURE) reconnectSoon()

        return stub.takeIf { state == ConnectivityState.READY }
    }

    override fun close() {
        reads.values.forEach(ReadBatcher::close)
        channel.shutdownNow()
    }

    /** Left alone, gRPC waits up to two minutes before it tries a restarted server again. */
    @Synchronized
    private fun reconnectSoon() {
        val now = System.nanoTime()
        if (now - lastReconnect < TimeUnit.SECONDS.toNanos(RECONNECT_SECONDS)) return

        lastReconnect = now
        channel.resetConnectBackoff()
    }
}
