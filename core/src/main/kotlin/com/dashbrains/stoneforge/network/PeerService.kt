package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.network.proto.JoinRequest
import com.dashbrains.stoneforge.network.proto.JoinResponse
import com.dashbrains.stoneforge.network.proto.PeerEnvelope
import com.dashbrains.stoneforge.network.proto.PeerGrpc
import com.dashbrains.stoneforge.network.proto.SendResponse
import com.dashbrains.stoneforge.network.proto.SendResponse.Refusal
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.range.JoinRefused
import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.NodeIdentity
import com.dashbrains.stoneforge.storage.NodeList
import com.dashbrains.stoneforge.storage.addressOf
import io.grpc.Status
import io.grpc.stub.ServerCallStreamObserver
import io.grpc.stub.StreamObserver
import org.rocksdb.RocksDBException
import org.slf4j.LoggerFactory
import java.io.IOException
import java.util.concurrent.CompletableFuture

private val logger = LoggerFactory.getLogger(PeerService::class.java)

/** Enough that a range which waits for its disk does not hold up the messages for the others. */
private const val MAX_UNHANDLED_BYTES = 16 * 1024 * 1024

internal fun interface PeerMessageReceiver {
    /** Must call [onHandled] once the message no longer takes up memory, also if it drops the message. */
    fun receive(sender: String, rangeId: Long, message: ReplicaMessage, onHandled: () -> Unit)
}

/**
 * Receives the messages of the other nodes and hands them to [receiver], or to [onNodeMessage] if they are
 * for the node as a whole.
 *
 * It asks gRPC for the next message of a node only while the unhandled ones of that node take up
 * less than [maxUnhandledBytes]. A slow node then makes the others hold their messages back, instead
 * of collecting them in its own memory.
 */
internal class PeerService(
    private val directory: PeerDirectory,
    private val nodes: () -> NodeList,
    /** Adds a node to the list and passes on the answer, or a [JoinRefused]. After any other failure the node may ask again. */
    private val onJoin: (ClusterNode) -> CompletableFuture<NodeList>,
    private val identity: NodeIdentity,
    private val onStorageFailure: (Exception) -> Unit,
    private val maxUnhandledBytes: Int = MAX_UNHANDLED_BYTES,
    /** Has to call the function that it gets once the message is handled. */
    private val onNodeMessage: (String, NodeMessage, onHandled: () -> Unit) -> Unit,
    private val receiver: PeerMessageReceiver,
) : PeerGrpc.PeerImplBase() {

    private val nodeId = identity.nodeId

    override fun join(request: JoinRequest, responses: StreamObserver<JoinResponse>) {
        val address = try {
            addressOf(request.host, request.port)
        } catch (invalid: IllegalArgumentException) {
            null
        }
        if (address == null || request.nodeId.isBlank() || request.instanceId == 0L) {
            return responses.onError(Status.INVALID_ARGUMENT.withDescription("a node that joins needs an ID, an address and an instance ID").asException())
        }

        onJoin(ClusterNode(request.nodeId, address, request.instanceId)).whenComplete { answer, failure ->
            when (failure) {
                null -> {
                    val met = directory.metFounders(answer)
                    responses.onNext(JoinAnswer(directory.founderAddresses(), identity.splitKeys, identity.copies, answer, met).toResponse())
                    responses.onCompleted()
                }
                is JoinRefused -> responses.onError(Status.FAILED_PRECONDITION.withDescription(failure.message).asException())
                else -> responses.onError(Status.UNAVAILABLE.withDescription("node $nodeId cannot change the list of nodes now").asException())
            }
        }
    }

    override fun deliverToReplicas(responses: StreamObserver<SendResponse>): StreamObserver<PeerEnvelope> {
        val stream = responses as ServerCallStreamObserver<SendResponse>
        stream.disableAutoRequest()
        stream.request(1)

        return Receiver(stream)
    }

    /** See [PeerEnvelope.getPlacementHash]. */
    private val placementHash = identity.placementHash()

    private inner class Receiver(private val stream: ServerCallStreamObserver<SendResponse>) : StreamObserver<PeerEnvelope> {
        private val window = ReceiveWindow(maxUnhandledBytes) { stream.request(1) }
        private var isClosed = false

        override fun onNext(envelope: PeerEnvelope) {
            if (isClosed) return

            if (envelope.to != nodeId) {
                return reject("node $nodeId got a message from ${envelope.from} to ${envelope.to}, check the member addresses")
            }
            if (envelope.placementHash != placementHash) {
                return reject("node $nodeId got a message from ${envelope.from}, which has other split keys, copies or founders in its settings")
            }
            if (envelope.instanceId == 0L) {
                return reject("node $nodeId got a message from ${envelope.from} without an instance ID")
            }

            val nodeMessages = try {
                envelope.messagesList.map(NodeMessageCodec::decode)
            } catch (failure: RuntimeException) {
                return reject("node $nodeId cannot read a message from ${envelope.from}")
            }

            val standing = try {
                nodeMessages.filterNotNull().filter(NodeMessage::isForAnyone).forEach { onNodeMessage(envelope.from, it) {} }
                directory.admit(envelope.from, envelope.instanceId)
            } catch (failure: Exception) {
                if (failure !is RocksDBException && failure !is IOException) throw failure

                isClosed = true
                onStorageFailure(failure)
                return stream.onError(Status.INTERNAL.withDescription("node $nodeId could not store the list of nodes or a peer").asException())
            }
            if (standing != Refusal.NONE) return finish(standing)
            if (envelope.messagesCount == 0) return stream.request(1)

            receiveAll(envelope, nodeMessages)
        }

        /** Hands over the messages one by one. A message that this node cannot read ends the stream, but not those before it. */
        private fun receiveAll(envelope: PeerEnvelope, nodeMessages: List<NodeMessage?>) {
            val sizes = envelope.messagesList.map { it.serializedSize + MESSAGE_OVERHEAD_BYTES }
            window.onReceived(sizes.sum())

            for ((index, message) in envelope.messagesList.withIndex()) {
                val size = sizes[index]
                val nodeMessage = nodeMessages[index]
                if (nodeMessage != null) {
                    if (nodeMessage.isForAnyone) window.onHandled(size) else onNodeMessage(envelope.from, nodeMessage) { window.onHandled(size) }
                    continue
                }

                val decoded = try {
                    PeerMessageCodec.decode(envelope.from, message)
                } catch (failure: RuntimeException) {
                    return reject("node $nodeId cannot read a message from ${envelope.from}")
                }

                receiver.receive(envelope.from, message.rangeId, decoded) { window.onHandled(size) }
            }
        }

        override fun onError(cause: Throwable) = Unit

        override fun onCompleted() {
            if (isClosed) return

            finish(Refusal.NONE)
        }

        private fun finish(refusal: Refusal) {
            isClosed = true
            val response = SendResponse.newBuilder().setRefusal(refusal)
            nodes().takeIf { it.version > 0 }?.let { response.setNodeList(it.toRecord()) }
            stream.onNext(response.build())
            stream.onCompleted()
        }

        private fun reject(reason: String) {
            isClosed = true
            logger.error(reason)
            stream.onError(Status.INVALID_ARGUMENT.withDescription(reason).asException())
        }
    }
}

/** Decides when a stream takes its next message. It asks for one at a time through [requestNext]. */
private class ReceiveWindow(private val maxBytes: Int, private val requestNext: () -> Unit) {
    private var unhandledBytes = 0L
    private var isRequested = true

    fun onReceived(size: Int) = update {
        isRequested = false
        unhandledBytes += size
    }

    fun onHandled(size: Int) = update { unhandledBytes -= size }

    private fun update(change: () -> Unit) {
        val isDue = synchronized(this) {
            change()
            (!isRequested && unhandledBytes < maxBytes).also { if (it) isRequested = true }
        }

        if (isDue) requestNext()
    }
}
