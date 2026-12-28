package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.network.proto.PeerEnvelope
import com.dashbrains.stoneforge.network.proto.PeerGrpc
import com.dashbrains.stoneforge.network.proto.PeerMessage
import com.dashbrains.stoneforge.network.proto.SendResponse
import com.dashbrains.stoneforge.network.proto.SendResponse.Refusal
import com.dashbrains.stoneforge.raft.PeerStream
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.storage.NodeList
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

private const val MAX_WAITING_BYTES = 8 * 1024 * 1024
private const val RECONNECT_SECONDS = 1L
private const val PROBE_TIMEOUT_SECONDS = 5L

/** A node that nobody sends anything to anymore learns within this time that it was removed. */
private const val STANDING_CHECK_SECONDS = 10L

/** How long a connection may be silent before gRPC checks it. gRPC raises lower values to 10 seconds. */
private const val KEEP_ALIVE_SECONDS = 10L
private const val KEEP_ALIVE_TIMEOUT_SECONDS = 5L

/**
 * Sends the messages of all ranges to the other nodes, one stream to each node. It drops a message to a node that is not
 * connected or too slow, because the sender learns of it or repeats what gets no answer.
 *
 * Each stream starts with the newest list of the nodes, and a newer one follows as soon as this node has it.
 */
internal class PeerConnections(
    private val nodeId: String,
    private val instanceId: Long,
    private val directory: PeerDirectory,
    /** See [PeerEnvelope.getPlacementHash]. */
    private val placementHash: Long,
    private val nanoTime: () -> Long,
    private val nodes: () -> NodeList,
    /** Gets the list that comes with an answer. It runs on a thread of gRPC, so it must not call back into this class. */
    private val onNodeList: (NodeList) -> Unit,
    private val onDisconnect: (PeerStream) -> Unit,
) : AutoCloseable {

    /** Guards the changes of [connections]. Sending over one that exists does not need it. */
    private val lock = Any()
    private val connections = ConcurrentHashMap<String, Connection>()

    @Volatile
    private var isClosed = false

    /** Follows the members from now on, also when no range sends anything to them. */
    fun start(executor: RaftNodeExecutor) {
        if (isClosed) return

        refresh()
        executor.schedule({ start(executor) }, RECONNECT_SECONDS, TimeUnit.SECONDS)
    }

    /**
     * Returns the stream to each node that accepts this one. It opens the missing ones, whether or not
     * this node has a range in common with the other. A stream that opens now can be missing until the next call.
     */
    fun streams(): Map<String, PeerStream> {
        val open = mutableMapOf<String, PeerStream>()
        for ((id, connection) in connections) connection.openIdentity()?.let { open[id] = it }

        return open
    }

    /** Connects to the nodes of the current list and brings it to them. Call it after the list has changed. */
    fun refresh() {
        val (current, retired) = synchronized(lock) {
            if (isClosed) return

            val addresses = directory.reachableNodes()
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
        for (connection in current) {
            connection.checkStanding()
            connection.shareNodes()
        }
    }

    /** Returns the stream that accepted the message, or null if it cannot arrive. */
    fun send(target: String, rangeId: Long, message: ReplicaMessage): PeerStream? =
        connectionTo(target)?.send { PeerMessageCodec.encode(rangeId, message) }

    /** Like the other [send], for a message that no replica receives. */
    fun send(target: String, message: NodeMessage): PeerStream? = connectionTo(target)?.send { NodeMessageCodec.encode(message) }

    private fun connectionTo(target: String): Connection? = connections[target] ?: connect(target)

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

        /** Opens a stream for the list if there is none, because no range may have anything to send to that node. */
        fun shareNodes(): Unit = synchronized(sendLock) {
            val list = nodes()
            if (list.version == 0L || nextProbe) return

            val open = stream.get() ?: openStream(probe = false)
            open?.takeIf { !it.probe && !it.isFinished }?.share(list)
        }

        fun openIdentity(): PeerStream? = synchronized(sendLock) {
            val current = stream.get()
            if (current == null && nextProbe) {
                probe()
                return null
            }

            return (current ?: openStream(probe = false))?.takeIf { !it.probe && !it.isFinished }?.identity
        }

        fun send(encode: () -> PeerMessage): PeerStream? = synchronized(sendLock) {
            val current = stream.get()
            if (current == null && nextProbe) {
                probe()
                return null
            }

            val open = if (current == null) openStream(probe = false) else current.takeIf { !it.probe && it.requests?.isReady == true }
            if (open?.requests == null || open.isFinished) return null

            return open.identity.takeIf { open.outgoing.add(encode()) }
        }

        private fun probe() {
            val requests = openStream(probe = true)?.requests ?: return

            lastCheck = nanoTime()
            requests.onNext(envelope(listOfNotNull(nodes().takeIf { it.version > 0 }?.let(::encodeNodes))))
            requests.onCompleted()
        }

        private fun envelope(messages: List<PeerMessage>): PeerEnvelope = PeerEnvelope.newBuilder()
            .setFrom(nodeId)
            .setTo(peerId)
            .setPlacementHash(placementHash)
            .setInstanceId(instanceId)
            .addAllMessages(messages)
            .build()

        private fun encodeNodes(list: NodeList): PeerMessage = NodeMessageCodec.encode(NodeMessage.Nodes(list))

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
            opened.requests = stub.deliverToReplicas(opened) as ClientCallStreamObserver<PeerEnvelope>
            if (!opened.probe) {
                logger.info("node {} connected to {}", nodeId, peerId)
                opened.share(nodes())
            }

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

            /** The version of the newest list that went into this stream. The [sendLock] guards it. */
            private var sharedVersion = 0L

            @Volatile
            var isFinished = false
                private set

            fun share(list: NodeList) {
                if (list.version > sharedVersion && outgoing.add(encodeNodes(list))) sharedVersion = list.version
            }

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
                        if (!channel.isShutdown && result.hasNodeList()) onNodeList(NodeList.of(result.nodeList))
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
