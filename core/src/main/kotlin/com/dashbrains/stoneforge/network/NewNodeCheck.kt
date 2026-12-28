package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.network.proto.PeerEnvelope
import com.dashbrains.stoneforge.network.proto.PeerGrpc
import com.dashbrains.stoneforge.network.proto.SendResponse
import com.dashbrains.stoneforge.network.proto.SendResponse.Refusal
import com.dashbrains.stoneforge.raft.Replacement
import io.grpc.Status
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder
import io.grpc.stub.StreamObserver
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

private const val ANSWER_TIMEOUT_SECONDS = 5L

/**
 * Finds out whether a new node runs at its address and has joined this cluster. Otherwise it could be added
 * before it asked who the members are. It would then find itself among them and could not start.
 */
internal class NewNodeCheck(private val nodeId: String, private val instanceId: Long, private val splitKeysHash: Long) {

    /** Returns what is wrong, or `null` if the new node is ready. */
    fun problemWith(replacement: Replacement): CompletableFuture<String?> {
        val address = replacement.address
        val channel = NettyChannelBuilder.forAddress(address.hostString, address.port).usePlaintext().build()
        val result = CompletableFuture<String?>()
        val place = "${address.hostString}:${address.port}"

        val requests = PeerGrpc.newStub(channel).withDeadlineAfter(ANSWER_TIMEOUT_SECONDS, TimeUnit.SECONDS).deliverTogether(
            object : StreamObserver<SendResponse> {
                override fun onNext(response: SendResponse) {
                    val hasJoined = response.refusal == Refusal.NONE
                    result.complete(if (hasJoined) null else "${replacement.new} at $place has not joined this cluster, so start it with the address of a running member")
                }

                override fun onError(cause: Throwable) {
                    val isOther = Status.fromThrowable(cause).code == Status.Code.INVALID_ARGUMENT
                    result.complete(if (isOther) "the node at $place is not ${replacement.new} or belongs to another cluster" else "${replacement.new} does not answer at $place")
                }

                override fun onCompleted() = Unit
            },
        )
        requests.onNext(
            PeerEnvelope.newBuilder().setFrom(nodeId).setTo(replacement.new).setSplitKeysHash(splitKeysHash).setInstanceId(instanceId).build(),
        )
        requests.onCompleted()

        return result.whenComplete { _, _ -> channel.shutdownNow() }
    }
}
