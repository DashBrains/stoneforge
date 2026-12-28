package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Write
import io.microraft.model.impl.DefaultRaftModelFactory
import io.microraft.model.message.AppendEntriesRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class LogBatchTest {

    @Test
    fun `keeps the entries up to the one that reaches the limit`() {
        val request = request(List(10) { 1_000 })

        assertEquals(listOf(1L, 2L, 3L), request.limitedTo(2_500).logEntries.map { it.index })
        assertEquals(listOf(1L), request.limitedTo(1).logEntries.map { it.index })
    }

    @Test
    fun `leaves a request within the limit alone`() {
        val request = request(List(10) { 1_000 })

        assertSame(request, request.limitedTo(20_000))
        assertSame(request, request.limitedTo(10_000))
        assertEquals(0, request(emptyList()).limitedTo(1).logEntries.size)
    }

    @Test
    fun `many tiny entries also reach the limit`() {
        assertEquals(10, request(List(100) { 0 }).limitedTo(320).logEntries.size)
    }

    @Test
    fun `refuses a write that does not fit in one message`() {
        assertFailsWith<IllegalArgumentException> { writeOf(Write.MAX_BYTES) }
    }

    private fun request(valueSizes: List<Int>): AppendEntriesRequest {
        val models = DefaultRaftModelFactory()
        val entries = valueSizes.mapIndexed { position, size ->
            models.createLogEntryBuilder().setIndex(position + 1L).setTerm(1).setOperation(LogOperation.ApplyWrite(writeOf(size))).build()
        }

        return models.createAppendEntriesRequestBuilder().setGroupId(raftGroupId(1)).setSender(ReplicaId("n1", 0)).setTerm(1)
            .setPreviousLogTerm(0).setPreviousLogIndex(0).setCommitIndex(0).setLogEntries(entries)
            .setQuerySequenceNumber(0).setFlowControlSequenceNumber(0).build()
    }

    private fun writeOf(valueSize: Int) = Write(listOf(Mutation.Put(Bytes.EMPTY, Bytes.of(ByteArray(valueSize)))))
}
