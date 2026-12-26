package com.dashbrains.stoneforge.client

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.client.proto.GetManyResponse
import com.dashbrains.stoneforge.client.proto.StoreGrpc
import com.dashbrains.stoneforge.network.MAX_MESSAGE_BYTES
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import io.grpc.ConnectivityState
import io.grpc.Context
import io.grpc.Deadline
import io.grpc.ManagedChannel
import io.grpc.Status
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

    private val batchers = Consistency.entries.associateWith { consistency ->
        ReadBatcher(timer) { keys, deadline -> readNow(keys, consistency, deadline) }
    }

    /** Shares requests with other reads, so it can wait for the answer to the request before. */
    fun readTogether(key: Bytes, consistency: Consistency, deadline: Deadline): ListenableFuture<Bytes?> =
        batchers.getValue(consistency).read(key, deadline)

    /** Returns the values of the first of these [keys], and at least one. Returns `null` while there is no connection. */
    fun readNow(keys: List<Bytes>, consistency: Consistency, deadline: Deadline): ListenableFuture<List<Bytes?>>? {
        // The gRPC context of one caller must not cancel the reads of others.
        val call = Context.ROOT.call {
            openStub()?.withDeadline(deadline)?.getMany(StoreProtocol.getManyRequest(keys, consistency))
        } ?: return null

        return Futures.transform(call, { valuesOf(it, keys.size) }, MoreExecutors.directExecutor())
    }

    /** Returns `null` while there is no connection, and starts to connect. */
    fun openStub(): StoreGrpc.StoreFutureStub? {
        val state = channel.getState(true)
        if (state == ConnectivityState.TRANSIENT_FAILURE) reconnectSoon()

        return stub.takeIf { state == ConnectivityState.READY }
    }

    override fun close() {
        batchers.values.forEach(ReadBatcher::close)
        channel.shutdownNow()
    }

    private fun valuesOf(response: GetManyResponse, keyCount: Int): List<Bytes?> {
        if (response.hasFailure()) throw StoreProtocol.exception(response.failure)
        if (response.valuesCount !in 1..keyCount) {
            throw Status.INTERNAL.withDescription("invalid read answer length").asRuntimeException()
        }

        return StoreProtocol.values(response)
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
