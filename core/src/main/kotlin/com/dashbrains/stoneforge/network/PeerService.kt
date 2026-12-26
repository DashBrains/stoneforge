package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.network.proto.PeerGrpc
import com.dashbrains.stoneforge.network.proto.PeerMessage
import com.dashbrains.stoneforge.network.proto.SendResponse
import com.dashbrains.stoneforge.raft.ReplicaMessage
import io.grpc.Status
import io.grpc.stub.ServerCallStreamObserver
import io.grpc.stub.StreamObserver
import org.slf4j.LoggerFactory

private val logger = LoggerFactory.getLogger(PeerService::class.java)

/** Enough that a range which waits for its disk does not hold up the messages for the others. */
private const val MAX_UNHANDLED_BYTES = 16 * 1024 * 1024

/** About what a small message takes up in memory beyond its content. */
private const val MESSAGE_OVERHEAD_BYTES = 512

internal fun interface PeerMessageReceiver {
    /** Must call [onHandled] once the message no longer takes up memory, also if it drops the message. */
    fun receive(sender: String, rangeId: Int, message: ReplicaMessage, onHandled: () -> Unit)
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
    private val members: Set<String>,
    /** See [PeerMessage.getSplitKeysHash]. */
    private val splitKeysHash: Long,
    private val maxUnhandledBytes: Int = MAX_UNHANDLED_BYTES,
    private val receiver: PeerMessageReceiver,
) : PeerGrpc.PeerImplBase() {

    override fun sendToRanges(responses: StreamObserver<SendResponse>): StreamObserver<PeerMessage> {
        val stream = responses as ServerCallStreamObserver<SendResponse>
        stream.disableAutoRequest()
        stream.request(1)

        return Receiver(stream)
    }

    private inner class Receiver(private val stream: ServerCallStreamObserver<SendResponse>) : StreamObserver<PeerMessage> {
        private val window = ReceiveWindow(maxUnhandledBytes) { stream.request(1) }
        private var isClosed = false

        override fun onNext(message: PeerMessage) {
            if (isClosed) return

            if (message.to != nodeId || message.from !in members) {
                return reject("node $nodeId got a message from ${message.from} to ${message.to}, check the member addresses")
            }
            if (message.splitKeysHash != splitKeysHash) {
                return reject("node $nodeId got a message from ${message.from}, which has other split keys in its settings")
            }

            val decoded = try {
                PeerMessageCodec.decode(message)
            } catch (failure: RuntimeException) {
                return reject("node $nodeId cannot read a message from ${message.from}: ${failure.message}")
            }

            val size = message.serializedSize + MESSAGE_OVERHEAD_BYTES
            window.onReceived(size)
            receiver.receive(message.from, message.rangeId, decoded) { window.onHandled(size) }
        }

        override fun onError(cause: Throwable) = Unit

        override fun onCompleted() {
            if (isClosed) return

            stream.onNext(SendResponse.getDefaultInstance())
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
