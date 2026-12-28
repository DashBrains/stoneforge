package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.network.proto.JoinRequest
import com.dashbrains.stoneforge.network.proto.JoinResponse
import com.dashbrains.stoneforge.network.proto.PeerGrpc
import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.NodeIdentity
import com.dashbrains.stoneforge.storage.NodeList
import com.dashbrains.stoneforge.storage.toPeerAddresses
import com.dashbrains.stoneforge.storage.toPeerRecords
import com.google.protobuf.ByteString
import io.grpc.Deadline
import io.grpc.ManagedChannel
import io.grpc.Status
import io.grpc.StatusRuntimeException
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder
import io.grpc.stub.StreamObserver
import java.net.InetSocketAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Longer than one write can take, because the member that is asked has to change the list first. */
private const val JOIN_TIMEOUT_SECONDS = 15L
private const val JOIN_RETRY_MILLIS = 100L

/**
 * What a new node needs to know about the cluster before it can start. The [nodes] contain the new node. The
 * [metFounders] are the instances of founders without a record.
 */
internal class JoinAnswer(
    val founders: Map<String, InetSocketAddress?>,
    val splitKeys: List<Bytes>,
    val copies: Int,
    val nodes: NodeList,
    val metFounders: Map<String, Long> = emptyMap(),
) {

    fun toResponse(): JoinResponse = JoinResponse.newBuilder()
        .addAllFounders(founders.toPeerRecords())
        .addAllSplitKeys(splitKeys.map { ByteString.copyFrom(it.toByteArray()) })
        .setCopies(copies)
        .setNodeList(nodes.toRecord())
        .putAllMetFounders(metFounders)
        .build()

    fun identityOf(node: ClusterNode) = NodeIdentity(node.id, founders.keys, splitKeys, node.instanceId, founders, copies)

    companion object {
        fun of(response: JoinResponse) = JoinAnswer(
            response.foundersList.toPeerAddresses(),
            response.splitKeysList.map { Bytes.of(it.toByteArray()) },
            response.copies,
            NodeList.of(response.nodeList),
            response.metFoundersMap,
        )
    }
}

/**
 * Asks the member at [seed] to add [node] to the list of nodes. The instance ID of the node must be on its
 * disk already. Asking again is harmless, so this goes on while the cluster is unavailable.
 */
internal fun joinCluster(node: ClusterNode, seed: InetSocketAddress): JoinAnswer {
    val channel = channelTo(seed)
    val deadline = Deadline.after(JOIN_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    val stub = PeerGrpc.newBlockingStub(channel).withWaitForReady().withDeadline(deadline)

    try {
        while (true) {
            val response = try {
                stub.join(requestOf(node))
            } catch (failure: StatusRuntimeException) {
                val code = failure.status.code
                if (code == Status.Code.UNAVAILABLE && !deadline.isExpired) {
                    TimeUnit.MILLISECONDS.sleep(minOf(JOIN_RETRY_MILLIS, deadline.timeRemaining(TimeUnit.MILLISECONDS).coerceAtLeast(0)))
                    continue
                }

                throw IllegalStateException(describe(failure.status, node, seed), failure)
            }

            val answer = JoinAnswer.of(response)
            val own = answer.nodes[node.id]
            check(answer.founders.isNotEmpty() && own?.instanceId == node.instanceId && !own.isRemoved) {
                "node ${node.id} got an answer from $seed that does not contain it"
            }

            return answer
        }
    } finally {
        channel.shutdownNow()
    }
}

/** Asks the member at [seed] once to store the address of [node]. Returns the list that contains it. */
internal fun updateAddress(node: ClusterNode, seed: InetSocketAddress): CompletableFuture<NodeList> {
    val channel = channelTo(seed)
    val result = CompletableFuture<NodeList>()

    PeerGrpc.newStub(channel).withDeadlineAfter(JOIN_TIMEOUT_SECONDS, TimeUnit.SECONDS).join(
        requestOf(node),
        object : StreamObserver<JoinResponse> {
            override fun onNext(response: JoinResponse) {
                // gRPC would drop a failure in here, and the caller would wait forever.
                try {
                    result.complete(NodeList.of(response.nodeList))
                } catch (invalid: IllegalArgumentException) {
                    result.completeExceptionally(invalid)
                }
            }

            override fun onError(cause: Throwable) {
                result.completeExceptionally(cause)
            }

            override fun onCompleted() = Unit
        },
    )

    return result.whenComplete { _, _ -> channel.shutdownNow() }
}

private fun channelTo(seed: InetSocketAddress): ManagedChannel =
    NettyChannelBuilder.forAddress(seed.hostString, seed.port).usePlaintext().maxInboundMessageSize(MAX_MESSAGE_BYTES).build()

private fun requestOf(node: ClusterNode): JoinRequest {
    val address = checkNotNull(node.address) { "node ${node.id} has no address" }

    return JoinRequest.newBuilder().setNodeId(node.id).setHost(address.hostString).setPort(address.port).setInstanceId(node.instanceId).build()
}

private fun describe(status: Status, node: ClusterNode, seed: InetSocketAddress): String = when (status.code) {
    Status.Code.FAILED_PRECONDITION -> "node ${node.id} could not join through $seed: ${status.description}"
    Status.Code.UNAVAILABLE, Status.Code.DEADLINE_EXCEEDED ->
        "node ${node.id} could not join through $seed within $JOIN_TIMEOUT_SECONDS seconds, because the member did not answer or the cluster has no majority"
    else -> "node ${node.id} could not join through $seed (${status.code}), so use the address of a running member"
}
