package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.network.proto.PeerGrpc
import com.dashbrains.stoneforge.network.proto.PeerBatch
import com.dashbrains.stoneforge.network.proto.PeerMessage
import com.dashbrains.stoneforge.network.proto.SendResponse
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.raft.ReplicaTransport
import io.grpc.ConnectivityState
import io.grpc.ManagedChannel
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder
import io.grpc.stub.ClientCallStreamObserver
import io.grpc.stub.StreamObserver
import org.slf4j.LoggerFactory
import java.net.InetSocketAddress
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

private val logger = LoggerFactory.getLogger(PeerConnections::class.java)

/**
 * Fits the largest message, which is a part of a data transfer. Its entries take up to 5 MiB, because
 * it ends with the entry that brings it to 1 MiB, and a write limits that entry to 4 MiB. The keys
 * where this part and the next one start can take 4 MiB each.
 */
const val MAX_MESSAGE_BYTES = 16 * 1024 * 1024

private const val MAX_WAITING_BYTES = 16 * 1024 * 1024
private const val RECONNECT_SECONDS = 1L
/** How long a connection may be silent before gRPC checks it. gRPC raises lower values to 10 seconds. */
private const val KEEP_ALIVE_SECONDS = 10L
private const val KEEP_ALIVE_TIMEOUT_SECONDS = 5L

/**
 * Sends messages to the other nodes, one stream to each. It drops a message to a node that is not
 * connected or too slow, because the sender learns of it or repeats what gets no answer.
 */
internal class PeerConnections(
    private val nodeId: String,
    addresses: Map<String, InetSocketAddress>,
    private val batchTimer: ScheduledExecutorService? = null,
    private val onSent: ((Int) -> Unit)? = null,
) : ReplicaTransport, AutoCloseable {

    private val connections = (addresses - nodeId).mapValues { (peerId, address) -> Connection(peerId, address) }

    override fun send(target: String, message: ReplicaMessage): Boolean = send(target, message, 0)

    fun send(target: String, message: ReplicaMessage, rangeId: Int): Boolean =
        connections.getValue(target).send(message, rangeId)

    override fun close() = connections.values.forEach { it.channel.shutdownNow() }

    private inner class Connection(private val peerId: String, address: InetSocketAddress) {
        val channel: ManagedChannel = NettyChannelBuilder.forAddress(address.hostString, address.port)
            .usePlaintext()
            .keepAliveTime(KEEP_ALIVE_SECONDS, TimeUnit.SECONDS)
            .keepAliveTimeout(KEEP_ALIVE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()

        private var stream: OpenStream? = null
        private var lastReconnect = System.nanoTime()
        private val pending = ArrayList<PeerMessage>()
        private var pendingBytes = 0

        @Synchronized
        fun send(message: ReplicaMessage, rangeId: Int): Boolean {
            val requests = readyStream() ?: return false
            val encoded = PeerMessageCodec.encode(nodeId, peerId, message).let {
                if (rangeId == 0) it else it.toBuilder().setRangeId(rangeId).build()
            }
            if (batchTimer == null) {
                sendFrame(requests, encoded)
            } else {
                val size = encoded.serializedSize + 5
                if (pendingBytes + size > MAX_MESSAGE_BYTES - 64) return false
                if (pending.isEmpty()) batchTimer.schedule(::flushBatch, 4, TimeUnit.MILLISECONDS)
                pending += encoded
                pendingBytes += size
            }

            return true
        }

        private fun readyStream(): ClientCallStreamObserver<PeerMessage>? {
            val open = stream
            return if (open == null) openStream() else open.requests?.takeIf { it.isReady }
        }

        @Synchronized
        private fun flushBatch() {
            val frame = PeerMessage.newBuilder().setFrom(nodeId).setTo(peerId)
                .setRangeBatch(PeerBatch.newBuilder().addAllMessages(pending)).build()
            pending.clear()
            pendingBytes = 0
            readyStream()?.let { sendFrame(it, frame) }
        }

        private fun sendFrame(requests: ClientCallStreamObserver<PeerMessage>, frame: PeerMessage) {
            requests.onNext(frame)
            onSent?.invoke(frame.serializedSize + 5)
        }

        private fun openStream(): ClientCallStreamObserver<PeerMessage>? {
            val state = channel.getState(true)
            if (state == ConnectivityState.TRANSIENT_FAILURE) reconnectSoon()
            if (state != ConnectivityState.READY) return null

            logger.info("node {} connected to {}", nodeId, peerId)
            // Stored before the call starts, because the call can fail at once.
            val opened = OpenStream()
            stream = opened
            opened.requests = PeerGrpc.newStub(channel).withOnReadyThreshold(MAX_WAITING_BYTES).send(opened)
                as ClientCallStreamObserver<PeerMessage>

            return opened.requests.takeIf { stream === opened }
        }

        /** Left alone, gRPC waits up to two minutes before it tries again, and a restarted node would miss all messages. */
        private fun reconnectSoon() {
            val now = System.nanoTime()
            if (now - lastReconnect < TimeUnit.SECONDS.toNanos(RECONNECT_SECONDS)) return

            lastReconnect = now
            channel.resetConnectBackoff()
        }

        @Synchronized
        private fun forget(closed: OpenStream, reason: String?) {
            if (stream !== closed) return

            stream = null
            logger.info("node {} lost its connection to {}: {}", nodeId, peerId, reason)
        }

        /** Notices when the stream ends. The other node sends nothing on it. */
        private inner class OpenStream : StreamObserver<SendResponse> {
            var requests: ClientCallStreamObserver<PeerMessage>? = null

            override fun onNext(value: SendResponse) = Unit

            override fun onError(cause: Throwable) = forget(this, cause.message)

            override fun onCompleted() = forget(this, reason = "closed by the other node")
        }
    }
}
