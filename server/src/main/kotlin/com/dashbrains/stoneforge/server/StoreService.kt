package com.dashbrains.stoneforge.server

import com.dashbrains.stoneforge.KeyValueStore
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.client.StoreProtocol
import com.dashbrains.stoneforge.client.proto.Failure
import com.dashbrains.stoneforge.client.proto.GetManyRequest
import com.dashbrains.stoneforge.client.proto.GetManyResponse
import com.dashbrains.stoneforge.client.proto.ScanRequest
import com.dashbrains.stoneforge.client.proto.ScanResponse
import com.dashbrains.stoneforge.client.proto.SplitRequest
import com.dashbrains.stoneforge.client.proto.SplitResponse
import com.dashbrains.stoneforge.client.proto.StoreGrpc
import com.dashbrains.stoneforge.client.proto.WriteRequest
import com.dashbrains.stoneforge.client.proto.WriteResponse
import io.grpc.Status
import io.grpc.stub.StreamObserver
import org.slf4j.LoggerFactory
import java.util.concurrent.CompletableFuture

private val logger = LoggerFactory.getLogger(StoreService::class.java)

/** Answers clients from [store]. */
internal class StoreService(private val store: KeyValueStore) : StoreGrpc.StoreImplBase() {

    override fun getMany(request: GetManyRequest, responses: StreamObserver<GetManyResponse>) = responses.answer(
        call = { store.getMany(StoreProtocol.keys(request), StoreProtocol.consistency(request)) },
        toResponse = StoreProtocol::getManyResponse,
        toFailure = { GetManyResponse.newBuilder().setFailure(it).build() },
    )

    override fun scan(request: ScanRequest, responses: StreamObserver<ScanResponse>) = responses.answer(
        call = { store.scan(StoreProtocol.scan(request), StoreProtocol.consistency(request)) },
        toResponse = StoreProtocol::scanResponse,
        toFailure = { ScanResponse.newBuilder().setFailure(it).build() },
    )

    override fun write(request: WriteRequest, responses: StreamObserver<WriteResponse>) = responses.answer(
        call = { store.write(StoreProtocol.write(request)) },
        toResponse = StoreProtocol::writeResponse,
        toFailure = { WriteResponse.newBuilder().setFailure(it).build() },
    )

    override fun split(request: SplitRequest, responses: StreamObserver<SplitResponse>) = responses.answer(
        call = { store.split(StoreProtocol.splitKey(request)) },
        toResponse = { SplitResponse.getDefaultInstance() },
        toFailure = { SplitResponse.newBuilder().setFailure(it).build() },
    )

    private fun <T, R> StreamObserver<R>.answer(
        call: () -> CompletableFuture<T>,
        toResponse: (T) -> R,
        toFailure: (Failure) -> R,
    ) {
        val result = try {
            call()
        } catch (invalid: IllegalArgumentException) {
            onError(Status.INVALID_ARGUMENT.withDescription(invalid.message).asException())
            return
        }

        result.whenComplete { value, failure ->
            when (failure) {
                null -> send(toResponse(value))
                is StoreException -> send(toFailure(StoreProtocol.failure(failure)))
                else -> {
                    logger.error("a call failed unexpectedly", failure)
                    onError(Status.INTERNAL.asException())
                }
            }
        }
    }

    private fun <R> StreamObserver<R>.send(response: R) {
        onNext(response)
        onCompleted()
    }
}
