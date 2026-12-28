package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.network.proto.PeerEnvelope
import com.dashbrains.stoneforge.network.proto.PeerGrpc
import com.dashbrains.stoneforge.network.proto.SendResponse
import com.dashbrains.stoneforge.network.proto.SendResponse.Refusal
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder
import io.grpc.stub.StreamObserver
import java.net.InetSocketAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

internal fun deliverToPeer(address: InetSocketAddress, envelope: PeerEnvelope): Refusal {
    val channel = NettyChannelBuilder.forAddress(address.hostString, address.port).usePlaintext().build()
    val result = CompletableFuture<Refusal>()

    try {
        val requests = PeerGrpc.newStub(channel).withWaitForReady().withDeadlineAfter(10, TimeUnit.SECONDS)
            .deliverToReplicas(object : StreamObserver<SendResponse> {
                override fun onNext(response: SendResponse) {
                    result.complete(response.refusal)
                }

                override fun onError(cause: Throwable) {
                    result.completeExceptionally(cause)
                }

                override fun onCompleted() = Unit
            })
        requests.onNext(envelope)
        requests.onCompleted()

        return result.get(10, TimeUnit.SECONDS)
    } finally {
        channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS)
    }
}
