package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.storage.RangeLeftException
import io.microraft.model.message.AppendEntriesSuccessResponse
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** This node is about to delete its replica, while calls still wait for the leader. */
internal class LeavingReplicaTest : FollowerTest() {

    @Test
    fun `a write that was sent waits for its answer and everything else goes on elsewhere`() {
        val sentWrite = replica.put(key, value)
        val request = awaitRequest<ReplicaMessage.ChangeRequest>()
        val read = replica.get(key)
        loop.runFor(10)
        sent.clear()

        val left = replica.leave()
        val late = replica.put(key, value)
        loop.runFor(10)

        assertFalse(left.isDone, "the write still waits")
        assertFalse(sentWrite.isDone)
        for (call in listOf(read, late, replica.get(key, Consistency.EVENTUAL))) assertIs<RangeLeftException>(failureOf(call))

        answer(ReplicaMessage.ChangeAnswer(request.callId, ChangeResult.Done(WriteResult.Applied)))
        assertEquals(WriteResult.Applied, sentWrite.getNow(null))
        assertTrue(left.isDone)
        assertEquals(emptyList(), sent, "nothing may be sent after the replica has left")
    }

    @Test
    fun `a write that the leader refused goes on elsewhere instead of being sent from here again`() {
        val call = replica.put(key, value)
        val request = awaitRequest<ReplicaMessage.ChangeRequest>()
        replica.leave()
        loop.runFor(10)

        answer(ReplicaMessage.CallFailed(request.callId, hadNoEffect = true))
        loop.runFor(500)

        assertIs<RangeLeftException>(failureOf(call))
        assertEquals(emptyList(), sent)
    }

    @Test
    fun `a write whose key moved goes on elsewhere, because this node may never apply the split`() {
        val call = replica.put(key, value)
        val request = awaitRequest<ReplicaMessage.ChangeRequest>()
        val left = replica.leave()
        loop.runFor(10)

        answer(ReplicaMessage.ChangeAnswer(request.callId, ChangeResult.KeysMoved))

        assertIs<RangeLeftException>(failureOf(call))
        assertTrue(left.isDone)
    }

    @Test
    fun `leaving takes no longer than a call when no answer arrives`() {
        val call = replica.put(key, value)
        awaitRequest<ReplicaMessage.ChangeRequest>()
        val left = replica.leave()

        repeat(8) {
            assertFalse(left.isDone)
            replicate(commitIndex = 0)
            loop.runFor(1_000)
        }

        assertIs<StoreException.OutcomeUnknown>(failureOf(call))
        assertTrue(left.isDone)
        assertEquals(emptyList(), sent)
    }

    @Test
    fun `a node that stops meanwhile ends the calls at once`() {
        val call = replica.put(key, value)
        awaitRequest<ReplicaMessage.ChangeRequest>()
        val left = replica.leave()
        loop.runFor(10)
        assertFalse(left.isDone)

        replica.stop()
        loop.runFor(10)

        assertIs<StoreException.OutcomeUnknown>(failureOf(call))
        assertTrue(left.isDone)
    }

    @Test
    fun `a replica on its way out refuses the requests of other nodes`() {
        replica.leave()
        loop.runFor(10)
        sent.clear()

        val read = ReplicaMessage.ReadRequest(1, Consistency.EVENTUAL, ticksLeft = 10, RangeRead.Keys(listOf(key)))
        for (request in listOf(read, ReplicaMessage.ReadIndexRequest(2))) replica.receive("n3", request)
        loop.runFor(10)

        assertEquals<List<ReplicaMessage>>(listOf(ReplicaMessage.CallFailed(1, hadNoEffect = true), ReplicaMessage.CallFailed(2, hadNoEffect = true)), sent)
    }

    /** The other one confirmed entries that this one may not have, or the other way around. */
    @Test
    fun `a Raft message for another replica of this node has no effect`() {
        raftMessages.clear()

        replicate(commitIndex = 0, writes = 1, receiver = 5)
        loop.runFor(100)
        assertEquals(emptyList(), raftMessages.filterIsInstance<AppendEntriesSuccessResponse>())

        replicate(commitIndex = 0, writes = 1)
        loop.runFor(100)
        assertEquals(1, raftMessages.filterIsInstance<AppendEntriesSuccessResponse>().single().lastLogIndex)
    }

    private fun failureOf(call: CompletableFuture<*>): Throwable? = call.handle { _, failure -> failure }.getNow(null)
}
