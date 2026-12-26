package com.dashbrains.stoneforge.client

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Condition
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.ScanPage
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.client.proto.CrossesRanges
import com.dashbrains.stoneforge.client.proto.Failure
import com.dashbrains.stoneforge.client.proto.GetManyRequest
import com.dashbrains.stoneforge.client.proto.GetManyResponse
import com.dashbrains.stoneforge.client.proto.GetValue
import com.dashbrains.stoneforge.client.proto.KeyValue
import com.dashbrains.stoneforge.client.proto.OutcomeUnknown
import com.dashbrains.stoneforge.client.proto.ScanRequest
import com.dashbrains.stoneforge.client.proto.ScanResponse
import com.dashbrains.stoneforge.client.proto.SplitRequest
import com.dashbrains.stoneforge.client.proto.Unavailable
import com.dashbrains.stoneforge.client.proto.WriteRequest
import com.dashbrains.stoneforge.client.proto.WriteResponse
import com.google.protobuf.ByteString
import com.dashbrains.stoneforge.client.proto.Condition as ConditionMessage
import com.dashbrains.stoneforge.client.proto.Consistency as ConsistencyMessage
import com.dashbrains.stoneforge.client.proto.Mutation as MutationMessage

/**
 * Converts between the store's types and the messages of `store.proto`. The client and the server
 * both use it. Decoding a request throws an [IllegalArgumentException] if the store would not accept it.
 */
object StoreProtocol {

    fun getManyRequest(keys: List<Bytes>, consistency: Consistency): GetManyRequest {
        require(keys.isNotEmpty()) { "a read needs at least one key" }

        val request = GetManyRequest.newBuilder().setConsistency(message(consistency))
        for (key in keys) request.addKeys(key.toByteString())

        return request.build()
    }

    fun keys(request: GetManyRequest): List<Bytes> {
        require(request.keysCount > 0) { "a read needs at least one key" }

        return request.keysList.map { it.toBytes() }
    }

    fun consistency(request: GetManyRequest): Consistency = consistency(request.consistency)

    fun getManyResponse(values: List<Bytes?>): GetManyResponse {
        val response = GetManyResponse.newBuilder()
        for (value in values) {
            val message = GetValue.newBuilder()
            value?.let { message.setValue(it.toByteString()) }
            response.addValues(message)
        }

        return response.build()
    }

    fun values(response: GetManyResponse): List<Bytes?> =
        response.valuesList.map { if (it.hasValue()) it.value.toBytes() else null }

    fun scanRequest(scan: Scan, consistency: Consistency): ScanRequest {
        val request = ScanRequest.newBuilder()
            .setStart(scan.start.toByteString())
            .setLimit(scan.limit)
            .setConsistency(message(consistency))
        scan.end?.let { request.setEnd(it.toByteString()) }

        return request.build()
    }

    fun scan(request: ScanRequest) =
        Scan(request.start.toBytes(), if (request.hasEnd()) request.end.toBytes() else null, request.limit)

    fun consistency(request: ScanRequest): Consistency = consistency(request.consistency)

    fun scanResponse(page: ScanPage): ScanResponse {
        val response = ScanResponse.newBuilder()
        for ((key, value) in page.entries) {
            response.addEntries(KeyValue.newBuilder().setKey(key.toByteString()).setValue(value.toByteString()))
        }
        page.nextKey?.let { response.setNextKey(it.toByteString()) }

        return response.build()
    }

    fun page(response: ScanResponse) = ScanPage(
        entries = response.entriesList.map { Entry(it.key.toBytes(), it.value.toBytes()) },
        nextKey = if (response.hasNextKey()) response.nextKey.toBytes() else null,
    )

    fun writeRequest(write: Write): WriteRequest {
        val request = WriteRequest.newBuilder()

        for (mutation in write.mutations) {
            val message = MutationMessage.newBuilder().setKey(mutation.key.toByteString())
            if (mutation is Mutation.Put) message.setValue(mutation.value.toByteString())
            request.addMutations(message)
        }
        for ((key, expectedValue) in write.conditions) {
            val message = ConditionMessage.newBuilder().setKey(key.toByteString())
            expectedValue?.let { message.setExpectedValue(it.toByteString()) }
            request.addConditions(message)
        }

        return request.build()
    }

    fun write(request: WriteRequest) = Write(
        mutations = request.mutationsList.map { message ->
            val key = message.key.toBytes()
            if (message.hasValue()) Mutation.Put(key, message.value.toBytes()) else Mutation.Delete(key)
        },
        conditions = request.conditionsList.map { message ->
            Condition(message.key.toBytes(), if (message.hasExpectedValue()) message.expectedValue.toBytes() else null)
        },
    )

    fun writeResponse(result: WriteResult): WriteResponse {
        val response = WriteResponse.newBuilder()
        if (result is WriteResult.ConditionFailed) response.setFailedCondition(result.key.toByteString())

        return response.build()
    }

    fun result(response: WriteResponse): WriteResult =
        if (response.hasFailedCondition()) WriteResult.ConditionFailed(response.failedCondition.toBytes()) else WriteResult.Applied

    fun splitRequest(key: Bytes): SplitRequest {
        require(key != Bytes.EMPTY) { "a split needs a key that is not empty, because the first range starts there" }
        // The log keeps the key like that of a write, so the same limit applies.
        Write(listOf(Mutation.Delete(key)))

        return SplitRequest.newBuilder().setKey(key.toByteString()).build()
    }

    fun splitKey(request: SplitRequest): Bytes = request.key.toBytes()

    fun failure(exception: StoreException): Failure {
        val failure = Failure.newBuilder()

        when (exception) {
            is StoreException.Unavailable -> failure.setUnavailable(Unavailable.getDefaultInstance())
            is StoreException.OutcomeUnknown -> failure.setOutcomeUnknown(OutcomeUnknown.getDefaultInstance())
            is StoreException.CrossesRanges -> failure.setCrossesRanges(CrossesRanges.newBuilder().setSplitKey(exception.splitKey.toByteString()))
        }

        return failure.build()
    }

    /** A reason this version does not know counts as unknown, which is always a safe answer. */
    fun exception(failure: Failure): StoreException = when (failure.reasonCase) {
        Failure.ReasonCase.UNAVAILABLE -> StoreException.Unavailable()
        Failure.ReasonCase.CROSSES_RANGES -> StoreException.CrossesRanges(failure.crossesRanges.splitKey.toBytes())
        Failure.ReasonCase.OUTCOME_UNKNOWN, Failure.ReasonCase.REASON_NOT_SET, null -> StoreException.OutcomeUnknown()
    }

    private fun message(consistency: Consistency): ConsistencyMessage = when (consistency) {
        Consistency.STRONG -> ConsistencyMessage.STRONG
        Consistency.BEST_EFFORT -> ConsistencyMessage.BEST_EFFORT
        Consistency.EVENTUAL -> ConsistencyMessage.EVENTUAL
    }

    /** A strong answer is right for every kind of read, also for one this version does not know. */
    private fun consistency(message: ConsistencyMessage): Consistency = when (message) {
        ConsistencyMessage.STRONG, ConsistencyMessage.UNRECOGNIZED -> Consistency.STRONG
        ConsistencyMessage.BEST_EFFORT -> Consistency.BEST_EFFORT
        ConsistencyMessage.EVENTUAL -> Consistency.EVENTUAL
    }

    private fun Bytes.toByteString(): ByteString = ByteString.copyFrom(toByteArray())

    private fun ByteString.toBytes(): Bytes = Bytes.of(toByteArray())
}
