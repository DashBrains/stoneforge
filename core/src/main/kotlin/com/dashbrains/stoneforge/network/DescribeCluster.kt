package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.network.proto.DescribeRequest
import com.dashbrains.stoneforge.network.proto.DescribeResponse
import com.dashbrains.stoneforge.network.proto.PeerGrpc
import com.dashbrains.stoneforge.storage.NodeIdentity
import com.dashbrains.stoneforge.storage.toPeerAddresses
import com.dashbrains.stoneforge.storage.toPeerRecords
import com.google.protobuf.ByteString
import io.grpc.Deadline
import io.grpc.Status
import io.grpc.StatusRuntimeException
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder
import java.net.InetSocketAddress
import java.util.concurrent.TimeUnit

private const val JOIN_TIMEOUT_SECONDS = 5L
private const val JOIN_RETRY_MILLIS = 100L

internal fun describeCluster(
    identity: NodeIdentity,
    settings: Map<String, InetSocketAddress>,
    current: Map<String, InetSocketAddress?>,
): DescribeResponse {
    val founders = identity.members.associateWith { settings[it] ?: current[it] ?: identity.founderAddresses[it] }

    return DescribeResponse.newBuilder()
        .addAllFounders(founders.toPeerRecords())
        .addAllSplitKeys(identity.splitKeys.map { ByteString.copyFrom(it.toByteArray()) })
        .addAllMembers(current.toPeerRecords())
        .setInstanceId(identity.instanceId)
        .build()
}

internal fun joinIdentity(nodeId: String, seed: InetSocketAddress): NodeIdentity {
    val channel = NettyChannelBuilder.forAddress(seed.hostString, seed.port)
        .usePlaintext()
        .maxInboundMessageSize(MAX_MESSAGE_BYTES)
        .build()
    val deadline = Deadline.after(JOIN_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    val stub = PeerGrpc.newBlockingStub(channel).withWaitForReady().withDeadline(deadline)

    try {
        while (true) {
            val response = try {
                stub.describe(DescribeRequest.getDefaultInstance())
            } catch (failure: StatusRuntimeException) {
                val code = failure.status.code
                if (code == Status.Code.UNAVAILABLE && !deadline.isExpired) {
                    TimeUnit.MILLISECONDS.sleep(minOf(JOIN_RETRY_MILLIS, deadline.timeRemaining(TimeUnit.MILLISECONDS)))
                    continue
                }
                if (code != Status.Code.UNAVAILABLE && code != Status.Code.DEADLINE_EXCEEDED) {
                    throw IllegalStateException("node $nodeId could not join through $seed ($code), so use the address of a running member", failure)
                }

                throw IllegalStateException("node $nodeId could not get the cluster description from $seed within $JOIN_TIMEOUT_SECONDS seconds", failure)
            }

            val founders = response.foundersList.toPeerAddresses()
            val members = response.membersList.toPeerAddresses()
            check(founders.isNotEmpty() && members.isNotEmpty()) { "node $nodeId received an empty cluster description from $seed" }
            check(nodeId !in founders && nodeId !in members) {
                "node $nodeId is already a founder or member of the cluster at $seed, so use a new node ID"
            }

            return NodeIdentity(
                nodeId, founders.keys, response.splitKeysList.map { Bytes.of(it.toByteArray()) },
                contacts = members, founderAddresses = founders,
            )
        }
    } finally {
        channel.shutdownNow()
    }
}
