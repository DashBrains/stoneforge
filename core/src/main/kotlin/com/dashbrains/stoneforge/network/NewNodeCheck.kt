package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.network.proto.PeerEnvelope
import com.dashbrains.stoneforge.network.proto.PeerGrpc
import com.dashbrains.stoneforge.network.proto.SendResponse
import com.dashbrains.stoneforge.network.proto.SendResponse.Refusal
import com.dashbrains.stoneforge.storage.NodeIdentity
import com.dashbrains.stoneforge.storage.NodeList
import io.grpc.Status
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder
import io.grpc.stub.StreamObserver
import java.net.InetSocketAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

private const val ANSWER_TIMEOUT_SECONDS = 5L

/**
 * Finds out whether a new node answers. Otherwise the ranges would wait for a node that is not there.
 */
internal class NewNodeCheck(
    private val identity: NodeIdentity,
    private val nodes: () -> NodeList,
    private val addressOf: (String) -> InetSocketAddress?,
) {

    /** Returns what is wrong, or `null` if the new node is ready. */
    fun problemWith(newNodeId: String): CompletableFuture<String?> {
        val address = addressOf(newNodeId) ?: return CompletableFuture.completedFuture("the address of $newNodeId is not known yet")

        val channel = NettyChannelBuilder.forAddress(address.hostString, address.port).usePlaintext().build()
        val result = CompletableFuture<String?>()
        val place = "${address.hostString}:${address.port}"

        val requests = PeerGrpc.newStub(channel).withDeadlineAfter(ANSWER_TIMEOUT_SECONDS, TimeUnit.SECONDS).deliverToReplicas(
            object : StreamObserver<SendResponse> {
                override fun onNext(response: SendResponse) {
                    result.complete(if (response.refusal == Refusal.NONE) null else "$newNodeId at $place refuses node ${identity.nodeId}")
                }

                override fun onError(cause: Throwable) {
                    val isOther = Status.fromThrowable(cause).code == Status.Code.INVALID_ARGUMENT
                    result.complete(if (isOther) "the node at $place is not $newNodeId or belongs to another cluster" else "$newNodeId does not answer at $place")
                }

                override fun onCompleted() = Unit
            },
        )
        requests.onNext(
            PeerEnvelope.newBuilder().setFrom(identity.nodeId).setTo(newNodeId).setPlacementHash(identity.placementHash()).setInstanceId(identity.instanceId)
                .addMessages(NodeMessageCodec.encode(NodeMessage.Nodes(nodes())))
                .build(),
        )
        requests.onCompleted()

        return result.whenComplete { _, _ -> channel.shutdownNow() }
    }
}
