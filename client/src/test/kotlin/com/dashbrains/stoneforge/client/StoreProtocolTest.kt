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
import com.dashbrains.stoneforge.client.proto.Failure
import com.dashbrains.stoneforge.client.proto.GetManyRequest
import com.dashbrains.stoneforge.client.proto.ScanRequest
import com.dashbrains.stoneforge.client.proto.WriteRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class StoreProtocolTest {

    private val key = Bytes.ofUtf8("key")
    private val value = Bytes.ofUtf8("value")

    @Test
    fun `keeps requests exactly, including empty and absent values`() {
        val write = Write(
            listOf(Mutation.Put(key, value), Mutation.Put(Bytes.EMPTY, Bytes.EMPTY), Mutation.Delete(key)),
            listOf(Condition(key, value), Condition(key, Bytes.EMPTY), Condition(key, null)),
        )

        assertEquals(write, StoreProtocol.write(StoreProtocol.writeRequest(write)))
        assertEquals(key, StoreProtocol.splitKey(StoreProtocol.splitRequest(key)))
        val keys = listOf(key, Bytes.EMPTY, key)
        assertEquals(keys, StoreProtocol.keys(StoreProtocol.getManyRequest(keys, Consistency.STRONG)))
        for (scan in listOf(Scan(Bytes.EMPTY, null, 1), Scan(key, Bytes.EMPTY, 7), Scan(key, value, 7))) {
            assertEquals(scan, StoreProtocol.scan(StoreProtocol.scanRequest(scan, Consistency.STRONG)))
        }
    }

    @Test
    fun `keeps the consistency of a read and reads strongly without a known one`() {
        for (consistency in Consistency.entries) {
            assertEquals(consistency, StoreProtocol.consistency(StoreProtocol.getManyRequest(listOf(key), consistency)))
            assertEquals(consistency, StoreProtocol.consistency(StoreProtocol.scanRequest(Scan(key, null, 1), consistency)))
        }

        assertEquals(Consistency.STRONG, StoreProtocol.consistency(GetManyRequest.getDefaultInstance()))
        assertEquals(Consistency.STRONG, StoreProtocol.consistency(GetManyRequest.newBuilder().setConsistencyValue(99).build()))
    }

    @Test
    fun `keeps answers exactly, including empty and absent values`() {
        val answers = listOf(null, Bytes.EMPTY, value, null)
        assertEquals(answers, StoreProtocol.values(StoreProtocol.getManyResponse(answers)))
        for (page in listOf(ScanPage(emptyList(), null), ScanPage(listOf(Entry(Bytes.EMPTY, value)), Bytes.EMPTY))) {
            assertEquals(page, StoreProtocol.page(StoreProtocol.scanResponse(page)))
        }
        for (result in listOf(WriteResult.Applied, WriteResult.ConditionFailed(Bytes.EMPTY))) {
            assertEquals(result, StoreProtocol.result(StoreProtocol.writeResponse(result)))
        }
    }

    @Test
    fun `keeps the kind of a failure and treats an unknown kind as an unknown outcome`() {
        assertIs<StoreException.Unavailable>(StoreProtocol.exception(StoreProtocol.failure(StoreException.Unavailable())))
        assertIs<StoreException.OutcomeUnknown>(StoreProtocol.exception(StoreProtocol.failure(StoreException.OutcomeUnknown())))
        assertIs<StoreException.OutcomeUnknown>(StoreProtocol.exception(Failure.getDefaultInstance()))
        val crossed = assertIs<StoreException.CrossesRanges>(StoreProtocol.exception(StoreProtocol.failure(StoreException.CrossesRanges(key))))
        assertEquals(key, crossed.splitKey)
    }

    @Test
    fun `refuses requests that the store does not accept`() {
        assertFailsWith<IllegalArgumentException> { StoreProtocol.getManyRequest(emptyList(), Consistency.STRONG) }
        assertFailsWith<IllegalArgumentException> { StoreProtocol.keys(GetManyRequest.getDefaultInstance()) }
        assertFailsWith<IllegalArgumentException> { StoreProtocol.write(WriteRequest.getDefaultInstance()) }
        assertFailsWith<IllegalArgumentException> { StoreProtocol.splitRequest(Bytes.EMPTY) }
        assertFailsWith<IllegalArgumentException> { StoreProtocol.scan(ScanRequest.getDefaultInstance()) }
    }
}
