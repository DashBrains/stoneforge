package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.network.proto.DescribeRequest
import com.dashbrains.stoneforge.network.proto.DescribeResponse
import com.dashbrains.stoneforge.network.proto.PeerEnvelope
import com.dashbrains.stoneforge.network.proto.PeerGrpc
import com.dashbrains.stoneforge.network.proto.PeerMessage
import com.dashbrains.stoneforge.network.proto.SendResponse
import com.dashbrains.stoneforge.network.proto.SendResponse.Refusal
import com.dashbrains.stoneforge.raft.PeerStream
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.storage.toPeerAddresses
import io.grpc.ConnectivityState
import io.grpc.Status
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder
import io.grpc.stub.ClientCallStreamObserver
import io.grpc.stub.StreamObserver
import io.microraft.executor.RaftNodeExecutor
import org.slf4j.LoggerFactory
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

private val logger = LoggerFactory.getLogger(PeerConnections::class.java)

/**
 * Fits the largest message, which is a part of a data transfer. Its entries take up to 5 MiB, because
 * it ends with the entry that brings it to 1 MiB, and a write limits that entry to 4 MiB. The keys
 * where this part and the next one start can take 4 MiB each.
 */
const val MAX_MESSAGE_BYTES = 16 * 1024 * 1024

private const val MAX_WAITING_BYTES = 16 * 1024 * 1024
private const val RECONNECT_SECONDS = 1L
private const val PROBE_TIMEOUT_SECONDS = 5L

/** A node that nobody sends anything to anymore learns within this time that it was removed. */
private const val STANDING_CHECK_SECONDS = 10L

/** How long a connection may be silent before gRPC checks it. gRPC raises lower values to 10 seconds. */
private const val KEEP_ALIVE_SECONDS = 10L
private const val KEEP_ALIVE_TIMEOUT_SECONDS = 5L

/** More than a node hears from others while its own connections are still being made. */
private const val LOST_AFTER_MEETINGS = 30

/**
 * Sends the messages of all ranges to the other nodes, one stream to each node. It drops a message to a node that is not
 * connected or too slow, because the sender learns of it or repeats what gets no answer.
 */
internal class PeerConnections(
    private val nodeId: String,
    private val instanceId: Long,
    private val directory: PeerDirectory,
    /** See [PeerEnvelope.getSplitKeysHash]. */
    private val splitKeysHash: Long,
    private val nanoTime: () -> Long,
    private val knownInstance: (String) -> Long?,
    private val onResponse: (String, SendResponse) -> Unit,
    private val onDisconnect: (PeerStream) -> Unit,
) : AutoCloseable {

    /** Guards the changes of [connections]. Sending over one that exists does not need it. */
    private val lock = Any()
    private val connections = ConcurrentHashMap<String, Connection>()

    /** How often this node heard from strangers since it last reached a node it knows. Only [refresh] uses it. */
    private var meetingsWhileLost = 0

    @Volatile
    private var isClosed = false

    /** Follows the members from now on, also when no range sends anything to them. */
    fun start(executor: RaftNodeExecutor) {
        if (isClosed) return

        executor.schedule({
            refresh()
            start(executor)
        }, RECONNECT_SECONDS, TimeUnit.SECONDS)
    }

    fun refresh() {
        val (current, retired) = synchronized(lock) {
            if (isClosed) return

            val addresses = directory.reachableNodes() - nodeId
            val retired = connections.values.filter { !it.isAt(addresses[it.peerId]) }
            retired.forEach { connections.remove(it.peerId) }
            for ((id, address) in addresses) {
                if (address != null && !connections.containsKey(id)) {
                    connections[id] = Connection(id, address)
                }
            }
            connections.values.toList() to retired
        }

        retired.forEach(Connection::close)
        current.forEach(Connection::checkStanding)

        askAboutStrangers(current)
    }

    private fun askAboutStrangers(current: List<Connection>) {
        val strangers = directory.takeStrangers()
        val asked = strangers + directory.introducedNodes()
        if (asked.isNotEmpty()) current.forEach { it.askAbout(asked) }

        if (current.any(Connection::isAccepted)) meetingsWhileLost = 0 else if (strangers.isNotEmpty()) meetingsWhileLost++
        if (meetingsWhileLost == LOST_AFTER_MEETINGS && strangers.isNotEmpty()) {
            logger.error(
                "node {} reaches none of the members it knows and hears from {} nodes it does not know. If the cluster replaced all others while this node was away, replace this node as well.",
                nodeId, strangers.size,
            )
        }
    }

    /** Returns the stream that accepted the message, or null if it cannot arrive. */
    fun send(target: String, rangeId: Long, message: ReplicaMessage): PeerStream? {
        val connection = connections[target] ?: connect(target) ?: return null

        return connection.send(rangeId, message)
    }

    /** Does not wait for the next [refresh], because a new member waits for its first message. */
    private fun connect(target: String): Connection? = synchronized(lock) {
        if (isClosed || target == nodeId) return null

        connections[target] ?: directory.reachableAddress(target)?.let { address -> Connection(target, address).also { connections[target] = it } }
    }

    override fun close() {
        val retired = synchronized(lock) {
            isClosed = true
            connections.values.toList().also { connections.clear() }
        }

        retired.forEach(Connection::close)
    }

    private inner class Connection(val peerId: String, private val address: InetSocketAddress) {
        private val channel = NettyChannelBuilder.forAddress(address.hostString, address.port)
            .usePlaintext()
            .keepAliveTime(KEEP_ALIVE_SECONDS, TimeUnit.SECONDS)
            .keepAliveTimeout(KEEP_ALIVE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()

        /** Guards the choice of the stream. Response callbacks never take this monitor, and nothing is written under it but a probe. */
        private val sendLock = Any()
        private val stream = AtomicReference<OpenStream?>()
        private var lastReconnect = nanoTime()
        private var lastCheck = nanoTime()

        /** Whether the other node has to accept this one before it gets messages. */
        @Volatile
        private var nextProbe = true
        private var refusedAt: Long? = null

        fun isAt(other: InetSocketAddress?): Boolean = other != null && address.hostString == other.hostString && address.port == other.port

        fun close() {
            channel.shutdownNow()
        }

        /** Asks whether the other node still accepts this one. It answers only if it does not. */
        fun checkStanding() {
            val due = synchronized(sendLock) {
                val open = stream.get()
                val isDue = nanoTime() - lastCheck >= TimeUnit.SECONDS.toNanos(STANDING_CHECK_SECONDS)

                if (open == null) {
                    if (nextProbe || isDue) probe()
                    return
                }

                open.takeIf { isDue && !it.probe && !it.isFinished && it.requests?.isReady == true }?.also { lastCheck = nanoTime() }
            }

            due?.write(emptyList())
        }

        private fun isReady(): Boolean = channel.getState(false) == ConnectivityState.READY

        /** Another node can have taken over the address, so an open connection alone says nothing. */
        fun isAccepted(): Boolean = isReady() && !nextProbe

        /** The answer comes later. Without one, the strangers send again and are asked about again. */
        fun askAbout(strangers: Set<String>) {
            if (!isReady()) return

            PeerGrpc.newStub(channel).withDeadlineAfter(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS).describe(
                DescribeRequest.getDefaultInstance(),
                object : StreamObserver<DescribeResponse> {
                    override fun onNext(value: DescribeResponse) {
                        val known = knownInstance(peerId)
                        if (known == null || known == value.instanceId) directory.introduce(peerId, strangers, value.membersList.toPeerAddresses())
                    }

                    override fun onError(cause: Throwable) = logger.debug("node {} got no list of the members from {}", nodeId, peerId, cause)

                    override fun onCompleted() = Unit
                },
            )
        }

        fun send(rangeId: Long, message: ReplicaMessage): PeerStream? = synchronized(sendLock) {
            val current = stream.get()
            if (current == null && nextProbe) {
                probe()
                return null
            }

            val open = if (current == null) openStream(probe = false) else current.takeIf { !it.probe && it.requests?.isReady == true }
            if (open?.requests == null || open.isFinished) return null

            return open.identity.takeIf { open.outgoing.add(PeerMessageCodec.encode(rangeId, message)) }
        }

        private fun probe() {
            val requests = openStream(probe = true)?.requests ?: return

            lastCheck = nanoTime()
            requests.onNext(envelope(emptyList()))
            requests.onCompleted()
        }

        private fun envelope(messages: List<PeerMessage>): PeerEnvelope = PeerEnvelope.newBuilder()
            .setFrom(nodeId)
            .setTo(peerId)
            .setSplitKeysHash(splitKeysHash)
            .setInstanceId(instanceId)
            .addAllMessages(messages)
            .build()

        private fun openStream(probe: Boolean): OpenStream? {
            val lastRefusal = refusedAt
            if (lastRefusal != null && nanoTime() - lastRefusal < TimeUnit.SECONDS.toNanos(RECONNECT_SECONDS)) return null
            val state = channel.getState(true)
            if (state == ConnectivityState.TRANSIENT_FAILURE) reconnectSoon()
            if (state != ConnectivityState.READY) return null

            val opened = OpenStream(probe)
            stream.set(opened)
            var stub = PeerGrpc.newStub(channel).withOnReadyThreshold(MAX_WAITING_BYTES)
            if (opened.probe) stub = stub.withDeadlineAfter(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            opened.requests = stub.deliverTogether(opened) as ClientCallStreamObserver<PeerEnvelope>
            if (!opened.probe) logger.info("node {} connected to {}", nodeId, peerId)

            return opened.takeIf { stream.get() === it }
        }

        /** Left alone, gRPC waits up to two minutes before it tries again, and a restarted node would miss all messages. */
        private fun reconnectSoon() {
            val now = nanoTime()
            if (now - lastReconnect < TimeUnit.SECONDS.toNanos(RECONNECT_SECONDS)) return

            lastReconnect = now
            channel.resetConnectBackoff()
        }

        private inner class OpenStream(val probe: Boolean) : StreamObserver<SendResponse> {
            val identity = PeerStream()
            var requests: ClientCallStreamObserver<PeerEnvelope>? = null
            val outgoing = OutgoingMessages(MAX_WAITING_BYTES, ::write)
            private var response: SendResponse? = null

            @Volatile
            var isFinished = false
                private set

            /** Messages that still wait when the stream ends are lost, like those that are on their way. */
            @Synchronized
            fun write(messages: List<PeerMessage>) {
                if (isFinished) return

                val current = requests ?: return
                try {
                    current.onNext(envelope(messages))
                } catch (failure: RuntimeException) {
                    current.cancel("could not send a message", failure)
                }
            }

            override fun onNext(value: SendResponse) {
                response = value
                isFinished = true
            }

            override fun onError(cause: Throwable) {
                finish(reason = Status.fromThrowable(cause).code.name)
            }

            override fun onCompleted() {
                finish(reason = null)
            }

            private fun finish(reason: String?) {
                isFinished = true
                try {
                    // Keep this stream in the slot until its result is recorded, so the next one cannot overtake it.
                    val result = response.takeIf { reason == null }
                    if (result != null) {
                        nextProbe = result.refusal != Refusal.NONE
                        refusedAt = if (nextProbe) nanoTime() else null
                        if (!channel.isShutdown) onResponse(peerId, result)
                    } else {
                        nextProbe = true
                    }
                    if (reason != null || result?.refusal != Refusal.NONE) {
                        logger.info("node {} lost its connection to {}: {}", nodeId, peerId, reason ?: result?.refusal)
                    }
                } finally {
                    stream.compareAndSet(this, null)
                    if (!probe) onDisconnect(identity)
                }
            }
        }
    }
}
