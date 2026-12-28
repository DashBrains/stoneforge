package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.network.proto.DescribeRequest
import com.dashbrains.stoneforge.network.proto.DescribeResponse
import com.dashbrains.stoneforge.network.proto.PeerEnvelope
import com.dashbrains.stoneforge.network.proto.PeerGrpc
import com.dashbrains.stoneforge.network.proto.SendResponse
import com.dashbrains.stoneforge.network.proto.SendResponse.Refusal
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.storage.KnownPeers
import com.dashbrains.stoneforge.storage.toPeerRecords
import io.grpc.Status
import io.grpc.stub.ServerCallStreamObserver
import io.grpc.stub.StreamObserver
import org.rocksdb.RocksDBException
import org.slf4j.LoggerFactory
import java.io.IOException
import java.net.InetSocketAddress

private val logger = LoggerFactory.getLogger(PeerService::class.java)

/** Enough that a range which waits for its disk does not hold up the messages for the others. */
private const val MAX_UNHANDLED_BYTES = 16 * 1024 * 1024

/** About what a small message takes up in memory beyond its content. */
private const val MESSAGE_OVERHEAD_BYTES = 512

internal fun interface PeerMessageReceiver {
    /** Must call [onHandled] once the message no longer takes up memory, also if it drops the message. */
    fun receive(sender: String, rangeId: Long, message: ReplicaMessage, onHandled: () -> Unit)
}

/**
 * Receives the messages of the other nodes and hands them to [receiver].
 *
 * It asks gRPC for the next message of a node only while the unhandled ones of that node take up
 * less than [maxUnhandledBytes]. A slow node then makes the others hold their messages back, instead
 * of collecting them in its own memory.
 */
internal class PeerService(
    private val nodeId: String,
    private val founders: Set<String>,
    private val directory: PeerDirectory,
    private val knownPeers: KnownPeers,
    /** See [PeerEnvelope.getSplitKeysHash]. */
    private val splitKeysHash: Long,
    private val voters: () -> Map<String, InetSocketAddress?>,
    private val description: () -> DescribeResponse?,
    private val onStorageFailure: (Exception) -> Unit,
    private val maxUnhandledBytes: Int = MAX_UNHANDLED_BYTES,
    private val receiver: PeerMessageReceiver,
) : PeerGrpc.PeerImplBase() {

    override fun describe(request: DescribeRequest, responses: StreamObserver<DescribeResponse>) {
        val response = description()
            ?: return responses.onError(Status.FAILED_PRECONDITION.withDescription("node $nodeId is not a member").asException())

        responses.onNext(response)
        responses.onCompleted()
    }

    override fun deliverTogether(responses: StreamObserver<SendResponse>): StreamObserver<PeerEnvelope> {
        val stream = responses as ServerCallStreamObserver<SendResponse>
        stream.disableAutoRequest()
        stream.request(1)

        return Receiver(stream)
    }

    private inner class Receiver(private val stream: ServerCallStreamObserver<SendResponse>) : StreamObserver<PeerEnvelope> {
        private val window = ReceiveWindow(maxUnhandledBytes) { stream.request(1) }
        private var isClosed = false

        override fun onNext(envelope: PeerEnvelope) {
            if (isClosed) return

            if (envelope.to != nodeId) {
                return reject("node $nodeId got a message from ${envelope.from} to ${envelope.to}, check the member addresses")
            }
            if (envelope.splitKeysHash != splitKeysHash) {
                return reject("node $nodeId got a message from ${envelope.from}, which has other split keys in its settings")
            }
            if (envelope.instanceId == 0L) {
                return reject("node $nodeId got a message from ${envelope.from} without an instance ID")
            }

            val knownInstance = knownPeers[envelope.from]
            val standing = peerStanding(envelope.from, envelope.instanceId, directory.membersForTraffic(), founders, knownInstance)
            if (standing == Refusal.UNKNOWN || standing == Refusal.REMOVED) directory.noteStranger(envelope.from)
            if (standing != Refusal.NONE) return finish(standing)

            val instance = try {
                knownInstance ?: knownPeers.remember(envelope.from, envelope.instanceId)
            } catch (failure: Exception) {
                if (failure !is RocksDBException && failure !is IOException) throw failure

                isClosed = true
                onStorageFailure(failure)
                return stream.onError(Status.INTERNAL.withDescription("node $nodeId could not record a peer").asException())
            }
            if (instance != envelope.instanceId) return finish(Refusal.OTHER_INSTANCE)
            if (envelope.messagesCount == 0) return stream.request(1)

            receiveAll(envelope)
        }

        /** Hands over the messages one by one. A message that this node cannot read ends the stream, but not those before it. */
        private fun receiveAll(envelope: PeerEnvelope) {
            val sizes = envelope.messagesList.map { it.serializedSize + MESSAGE_OVERHEAD_BYTES }
            window.onReceived(sizes.sum())

            for ((message, size) in envelope.messagesList.zip(sizes)) {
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
            if (refusal == Refusal.REMOVED || refusal == Refusal.OTHER_INSTANCE) response.addAllVoters(voters().toPeerRecords())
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
