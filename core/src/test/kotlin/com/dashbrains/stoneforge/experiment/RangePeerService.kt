package com.dashbrains.stoneforge.experiment

import com.dashbrains.stoneforge.network.PeerMessageCodec
import com.dashbrains.stoneforge.network.proto.PeerGrpc
import com.dashbrains.stoneforge.network.proto.PeerMessage
import com.dashbrains.stoneforge.network.proto.SendResponse
import com.dashbrains.stoneforge.raft.Replica
import io.grpc.stub.ServerCallStreamObserver
import io.grpc.stub.StreamObserver
import io.microraft.executor.RaftNodeExecutor
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReferenceArray

internal data class HostedRange(val replica: Replica, val executor: RaftNodeExecutor)

internal class RangePeerService(
    private val nodeId: String,
    private val members: Set<String>,
    private val ranges: AtomicReferenceArray<HostedRange>,
    private val receiveWindow: Int,
) : PeerGrpc.PeerImplBase() {
    override fun send(responses: StreamObserver<SendResponse>): StreamObserver<PeerMessage> {
        val stream = responses as ServerCallStreamObserver<SendResponse>
        stream.disableAutoRequest()
        stream.request(receiveWindow)

        return object : StreamObserver<PeerMessage> {
            override fun onNext(frame: PeerMessage) {
                check(frame.to == nodeId && frame.from in members)
                if (!frame.hasRangeBatch()) {
                    val range = deliver(frame)
                    if (range == null) stream.request(1) else range.executor.execute { stream.request(1) }
                    return
                }

                val handled = HashSet<HostedRange>()
                for (message in frame.rangeBatch.messagesList) {
                    check(message.from == frame.from && message.to == frame.to)
                    deliver(message)?.let(handled::add)
                }
                if (handled.isEmpty()) {
                    stream.request(1)
                    return
                }
                val remaining = AtomicInteger(handled.size)
                handled.forEach { range ->
                    range.executor.execute {
                        if (remaining.decrementAndGet() == 0) stream.request(1)
                    }
                }
            }

            override fun onError(cause: Throwable) = Unit

            override fun onCompleted() {
                stream.onNext(SendResponse.getDefaultInstance())
                stream.onCompleted()
            }
        }
    }

    private fun deliver(message: PeerMessage): HostedRange? {
        val range = ranges.get(message.rangeId - 1) ?: return null
        range.replica.receive(message.from, PeerMessageCodec.decode(message))
        return range
    }
}
