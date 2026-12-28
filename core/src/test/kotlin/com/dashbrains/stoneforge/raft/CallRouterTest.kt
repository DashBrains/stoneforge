package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.OutsideRangeException
import io.microraft.model.message.PreVoteRequest
import io.microraft.model.message.VoteRequest
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

internal class CallRouterTest : FollowerTest() {

    @Test
    fun `sends a write again only after an answer to the last attempt`() {
        val call = replica.put(key, value)
        val first = awaitRequest<ReplicaMessage.ChangeRequest>()

        answer(ReplicaMessage.CallFailed(first.callId, hadNoEffect = true))
        val second = awaitRequest<ReplicaMessage.ChangeRequest>()
        assertEquals(first.change, second.change)

        // The network can repeat an answer. The second write may be in the log of the leader by now.
        answer(ReplicaMessage.CallFailed(first.callId, hadNoEffect = true))
        loop.runFor(1_000)
        assertEquals(emptyList(), sent)

        answer(ReplicaMessage.ChangeAnswer(second.callId, ChangeResult.Done(WriteResult.Applied)))
        assertEquals(WriteResult.Applied, call.getNow(null))
    }

    /** The follower that was refused takes over and has the write in its own log when the refusal arrives again. */
    @Test
    fun `a new leader logs a write once although an old refusal is repeated`() {
        val call = replica.put(key, value)
        val refusal = ReplicaMessage.CallFailed(awaitRequest<ReplicaMessage.ChangeRequest>().callId, hadNoEffect = true)
        answer(refusal)
        // Every other attempt fails as well until the test elects this node.
        isLeaderConnected = false
        elect()
        assertEquals(true, loop.runUntil(1_000) { loggedWrites().isNotEmpty() }, "the new leader did not log the write")

        answer(refusal)
        replica.connectionLost(leaderStream)
        loop.runFor(1_000)
        assertEquals(false, call.isDone)
        assertEquals(1, loggedWrites().size)
        replica.stop()
        loop.runFor(10)

        assertIs<StoreException.OutcomeUnknown>(failureOf(call))
    }

    @Test
    fun `never sends a write again that may take effect`() {
        val unanswered = replica.put(key, value)
        awaitRequest<ReplicaMessage.ChangeRequest>()
        val failed = replica.put(key, value)
        answer(ReplicaMessage.CallFailed(awaitRequest<ReplicaMessage.ChangeRequest>().callId, hadNoEffect = false))

        assertIs<StoreException.OutcomeUnknown>(failureOf(failed))
        repeat(8) {
            assertEquals(false, unanswered.isDone)
            replicate(commitIndex = 0)
            loop.runFor(1_000)
        }

        assertIs<StoreException.OutcomeUnknown>(failureOf(unanswered))
        assertEquals(emptyList(), sent)
    }

    @Test
    fun `a write that was never sent had no effect`() {
        isLeaderConnected = false
        val call = replica.put(key, value)
        loop.runFor(2_000)
        assertEquals(false, call.isDone)

        isLeaderConnected = true
        replicate(commitIndex = 0)
        answer(ReplicaMessage.ChangeAnswer(awaitRequest<ReplicaMessage.ChangeRequest>().callId, ChangeResult.Done(WriteResult.ConditionFailed(key))))
        assertEquals(WriteResult.ConditionFailed(key), call.getNow(null))

        isLeaderConnected = false
        val second = replica.put(key, value)
        loop.runFor(8_100)
        assertIs<StoreException.Unavailable>(failureOf(second))
    }

    @Test
    fun `a strong read waits until the node has applied what the leader names`() {
        val call = replica.get(key)
        answer(ReplicaMessage.ReadIndex(awaitRequest<ReplicaMessage.ReadIndexRequest>().callId, index = 1))

        replicate(commitIndex = 0, writes = 1)
        loop.runFor(500)
        assertEquals(false, call.isDone)

        replicate(commitIndex = 1)
        loop.runFor(200)
        assertEquals(value, call.getNow(null))
    }

    @Test
    fun `a best-effort read sees new data if the node catches up in time`() {
        val call = replica.get(key, Consistency.BEST_EFFORT)
        answer(ReplicaMessage.ReadIndex(awaitRequest<ReplicaMessage.ReadIndexRequest>().callId, index = 1))
        loop.runFor(500)
        assertEquals(false, call.isDone)

        replicate(commitIndex = 0, writes = 1)
        replicate(commitIndex = 1)
        loop.runFor(200)

        assertEquals(value, call.getNow(null))
    }

    @Test
    fun `a read that knows its index asks no more, whatever arrives again`() {
        val call = replica.get(key)
        val id = awaitRequest<ReplicaMessage.ReadIndexRequest>().callId
        answer(ReplicaMessage.ReadIndex(id, index = 1))

        answer(ReplicaMessage.CallFailed(id, hadNoEffect = true))
        loop.runFor(2_500)

        assertEquals(emptyList(), sent)
        assertEquals(false, call.isDone)
    }

    @Test
    fun `a strong read asks again when no answer arrives`() {
        val call = replica.get(key)
        awaitRequest<ReplicaMessage.ReadIndexRequest>()

        val repeated = awaitRequest<ReplicaMessage.ReadIndexRequest>()
        answer(ReplicaMessage.ReadIndex(repeated.callId, index = 0))

        assertEquals(true, call.isDone)
        assertEquals(null, call.getNow(value))
    }

    @Test
    fun `reads differ in what they do when the leader does not answer`() {
        val eventual = replica.get(key, Consistency.EVENTUAL)
        val bestEffort = replica.get(key, Consistency.BEST_EFFORT)
        val strong = replica.get(key)

        loop.runFor(0)
        assertEquals(listOf(true, false, false), listOf(eventual, bestEffort, strong).map { it.isDone })
        loop.runFor(1_100)
        assertEquals(listOf(null, null), listOf(eventual, bestEffort).map { it.getNow(value) })
        assertEquals(false, strong.isDone)
        loop.runFor(7_000)
        assertIs<StoreException.Unavailable>(failureOf(strong))
    }

    @Test
    fun `a best-effort read does not wait for a leader that refuses`() {
        val call = replica.get(key, Consistency.BEST_EFFORT)

        answer(ReplicaMessage.CallFailed(awaitRequest<ReplicaMessage.ReadIndexRequest>().callId, hadNoEffect = true))

        assertEquals(true, call.isDone)
    }

    @Test
    fun `a write whose key moved leaves the range once this node has applied the split`() {
        val call = replica.put(key, value)
        answer(ReplicaMessage.ChangeAnswer(awaitRequest<ReplicaMessage.ChangeRequest>().callId, ChangeResult.KeysMoved))
        loop.runFor(1_000)
        assertEquals(false, call.isDone, "this node would only find the same range again")
        assertEquals(emptyList(), sent)

        replicateSplit()
        loop.runFor(200)

        assertIs<OutsideRangeException>(failureOf(call))
    }

    @Test
    fun `a write whose key moved had no effect if this node never learns of the split`() {
        val call = replica.put(key, value)
        answer(ReplicaMessage.ChangeAnswer(awaitRequest<ReplicaMessage.ChangeRequest>().callId, ChangeResult.KeysMoved))

        repeat(8) {
            assertEquals(false, call.isDone)
            replicate(commitIndex = 0)
            loop.runFor(1_000)
        }

        assertIs<StoreException.Unavailable>(failureOf(call))
    }

    @Test
    fun `a read that was already waiting leaves the range when a split moves its key`() {
        val strong = replica.get(key)
        answer(ReplicaMessage.ReadIndex(awaitRequest<ReplicaMessage.ReadIndexRequest>().callId, index = 1))
        assertEquals(false, strong.isDone)

        replicateSplit()
        loop.runFor(200)

        assertIs<OutsideRangeException>(failureOf(strong))
        assertIs<OutsideRangeException>(failureOf(replica.get(key, Consistency.EVENTUAL)))
    }

    /** A call that comes from another range brings the rest of its time. */
    @Test
    fun `a call without any time left ends at once`() {
        val write = replica.write(Write(listOf(Mutation.Delete(key))), CallTime(ticksLeft = 0))
        val read = replica.get(key, Consistency.STRONG, CallTime(ticksLeft = 0))
        loop.runFor(10)

        assertEquals(emptyList(), sent)
        for (call in listOf(write, read)) assertIs<StoreException.Unavailable>(failureOf(call))
    }

    @Test
    fun `a split without an answer has an unknown outcome`() {
        val call = replica.split(key)
        assertEquals(key, assertIs<LogOperation.Split>(awaitRequest<ReplicaMessage.ChangeRequest>().change).key)

        repeat(9) {
            replicate(commitIndex = 0)
            loop.runFor(1_000)
        }

        assertIs<StoreException.OutcomeUnknown>(failureOf(call))
        assertEquals(emptyList(), sent)
    }

    private fun replicateSplit() {
        replicate(commitIndex = 0, listOf(LogOperation.Split(key, newRangeId = 9)))
        replicate(commitIndex = 1)
    }

    @Test
    fun `a node that does not lead refuses the calls of others`() {
        replica.receive("n3", ReplicaMessage.ChangeRequest(1, LogOperation.ApplyWrite(Write(listOf(Mutation.Delete(key))))))
        replica.receive("n3", ReplicaMessage.ReadIndexRequest(2))
        loop.runFor(10)

        assertEquals(setOf<ReplicaMessage>(ReplicaMessage.CallFailed(1, hadNoEffect = true), ReplicaMessage.CallFailed(2, hadNoEffect = true)), sent.toSet())
    }

    @Test
    fun `a node that stops ends the calls that wait`() {
        val write = replica.put(key, value)
        val read = replica.get(key)
        loop.runFor(10)
        replica.stop()
        loop.runFor(10)

        assertIs<StoreException.OutcomeUnknown>(failureOf(write))
        assertIs<StoreException.Unavailable>(failureOf(read))
    }

    /** Lets the node win the next election with the votes of n3. */
    private fun elect() {
        val builders = { term: Int, isPreVote: Boolean ->
            if (isPreVote) {
                models.createPreVoteResponseBuilder().setGroupId(raftGroupId(1)).setSender(ReplicaId("n3", 0)).setTerm(term).setGranted(true).build()
            } else {
                models.createVoteResponseBuilder().setGroupId(raftGroupId(1)).setSender(ReplicaId("n3", 0)).setTerm(term).setGranted(true).build()
            }
        }
        raftMessages.clear()
        assertEquals(true, loop.runUntil(10_000) { raftMessages.any { it is PreVoteRequest } }, "the node started no election")
        replica.receive("n3", ReplicaMessage.Raft(builders(raftMessages.last { it is PreVoteRequest }.term, true), receiver = 0))
        assertEquals(true, loop.runUntil(1_000) { raftMessages.any { it is VoteRequest } }, "the node asked for no vote")
        replica.receive("n3", ReplicaMessage.Raft(builders(raftMessages.last { it is VoteRequest }.term, false), receiver = 0))
    }

    private fun loggedWrites(): List<Long> = RocksRaftStore(database, KeyRange.ALL, ReplicaId("n1", 0), setOf("n1", "n2", "n3")).restore().logEntries
        .filter { it.operation is LogOperation.ApplyWrite }.map { it.index }

    private fun failureOf(call: CompletableFuture<*>): Throwable? = call.handle { _, failure -> failure }.getNow(null)
}
