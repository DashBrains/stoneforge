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

/**
 * Receives the messages of the other nodes and hands them to [receive].
 *
 * It asks gRPC for the next message of a node only when [afterReceived] runs the given task, once
 * the last message is handled. A slow node then makes the others hold their messages back, instead
 * of collecting them in its own memory.
 */
internal class PeerService(
    private val nodeId: String,
    private val members: Set<String>,
    private val receive: (sender: String, message: ReplicaMessage) -> Unit,
    private val afterReceived: (task: () -> Unit) -> Unit,
) : PeerGrpc.PeerImplBase() {

    override fun send(responses: StreamObserver<SendResponse>): StreamObserver<PeerMessage> {
        val stream = responses as ServerCallStreamObserver<SendResponse>
        stream.disableAutoRequest()
        stream.request(1)

        return Receiver(stream)
    }

    private inner class Receiver(private val stream: ServerCallStreamObserver<SendResponse>) : StreamObserver<PeerMessage> {
        private var isClosed = false

        override fun onNext(message: PeerMessage) {
            if (isClosed) return

            if (message.to != nodeId || message.from !in members) {
                return reject("node $nodeId got a message from ${message.from} to ${message.to}, check the member addresses")
            }

            val decoded = try {
                PeerMessageCodec.decode(message)
            } catch (failure: RuntimeException) {
                return reject("node $nodeId cannot read a message from ${message.from}: ${failure.message}")
            }

            receive(message.from, decoded)
            afterReceived { stream.request(1) }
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
