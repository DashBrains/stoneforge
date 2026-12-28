package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import java.net.InetSocketAddress
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals

internal class ChangeDisconnectTest : FollowerTest() {

    @Test
    fun `an unanswered write becomes unknown after its stream breaks without being sent again`() {
        val call = replica.put(key, value)
        awaitRequest<ReplicaMessage.ChangeRequest>()
        replica.connectionLost(leaderStream)
        leaderStream = PeerStream()

        loop.runFor(350)
        assertEquals(false, call.isDone)
        loop.runFor(650)

        assertIs<StoreException.OutcomeUnknown>(failureOf(call))
        assertEquals(emptyList(), sent)
    }

    @Test
    fun `a break does not prolong a write that has less time left than the grace period`() {
        val call = replica.write(Write(listOf(Mutation.Put(key, value))), CallTime(ticksLeft = 3))
        awaitRequest<ReplicaMessage.ChangeRequest>()

        replica.connectionLost(leaderStream)
        loop.runFor(350)

        assertIs<StoreException.OutcomeUnknown>(failureOf(call))
    }

    @Test
    fun `an answer during the grace period still completes the write`() {
        val call = replica.put(key, value)
        val request = awaitRequest<ReplicaMessage.ChangeRequest>()
        replica.connectionLost(leaderStream)
        loop.runFor(300)

        answer(ReplicaMessage.ChangeAnswer(request.callId, ChangeResult.Done(WriteResult.Applied)))

        assertEquals(WriteResult.Applied, call.getNow(null))
        assertEquals(emptyList(), sent)
    }

    @Test
    fun `a refusal during the grace period still permits a retry with a fresh ID`() {
        val call = replica.put(key, value)
        val first = awaitRequest<ReplicaMessage.ChangeRequest>()
        replica.connectionLost(leaderStream)
        leaderStream = PeerStream()
        loop.runFor(200)

        answer(ReplicaMessage.CallFailed(first.callId, hadNoEffect = true))
        val second = awaitRequest<ReplicaMessage.ChangeRequest>()
        assertEquals(first.change, second.change)
        assertNotEquals(first.callId, second.callId)
        loop.runFor(600)
        assertEquals(false, call.isDone)
        answer(ReplicaMessage.ChangeAnswer(second.callId, ChangeResult.Done(WriteResult.Applied)))

        assertEquals(WriteResult.Applied, call.getNow(null))
        assertEquals(emptyList(), sent)
    }

    @Test
    fun `a late break only ends the write sent over the old stream`() {
        val oldStream = leaderStream
        val old = replica.put(key, value)
        awaitRequest<ReplicaMessage.ChangeRequest>()
        leaderStream = PeerStream()
        val current = replica.put(key, value)
        val request = awaitRequest<ReplicaMessage.ChangeRequest>()

        replica.connectionLost(oldStream)
        loop.runFor(1_000)

        assertIs<StoreException.OutcomeUnknown>(failureOf(old))
        assertEquals(false, current.isDone)
        answer(ReplicaMessage.ChangeAnswer(request.callId, ChangeResult.Done(WriteResult.Applied)))
        assertEquals(WriteResult.Applied, current.getNow(null))
    }

    @Test
    fun `a stream break leaves an unsent write free to retry`() {
        val oldStream = leaderStream
        isLeaderConnected = false
        val call = replica.put(key, value)
        loop.runFor(10)
        assertEquals(emptyList(), sent)

        replica.connectionLost(oldStream)
        loop.runFor(1_000)
        assertEquals(false, call.isDone)
        leaderStream = PeerStream()
        isLeaderConnected = true
        val request = awaitRequest<ReplicaMessage.ChangeRequest>()
        answer(ReplicaMessage.ChangeAnswer(request.callId, ChangeResult.Done(WriteResult.Applied)))

        assertEquals(WriteResult.Applied, call.getNow(null))
    }

    @Test
    fun `a split and a replacement step both become unknown when their stream breaks`() {
        val split = replica.split(key)
        assertIs<LogOperation.Split>(awaitRequest<ReplicaMessage.ChangeRequest>().change)
        val step = replica.advance(Replacement("n3", "n4", InetSocketAddress.createUnresolved("new.example", 7_000)))
        awaitRequest<ReplicaMessage.ReplacementRequest>()

        replica.connectionLost(leaderStream)
        loop.runFor(1_000)

        assertIs<StoreException.OutcomeUnknown>(failureOf(split))
        assertIs<StoreException.OutcomeUnknown>(failureOf(step))
        assertEquals(emptyList(), sent)
    }

    private fun failureOf(call: CompletableFuture<*>): Throwable? = call.handle { _, failure -> failure }.getNow(null)
}
