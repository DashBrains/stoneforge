package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.StoreException
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

internal class ReplacementRoutingTest : FollowerTest() {
    private val replacement = Replacement("n3", "n4")

    @Test
    fun `a follower takes the next step through the leader`() {
        val call = replica.advance(replacement)
        val request = awaitRequest<ReplicaMessage.MembersRequest>()
        assertEquals(replacement, request.plan)
        assertEquals(listOf("n2"), targets)

        val added = MembersStep.AddLearner(replacement.new)
        answer(ReplicaMessage.MembersAnswer(request.callId, added))

        assertEquals(added, call.join())
    }

    @Test
    fun `a follower reports the failure that the leader returns`() {
        for (hadNoEffect in listOf(true, false)) {
            val call = replica.advance(replacement)
            val request = awaitRequest<ReplicaMessage.MembersRequest>()
            answer(ReplicaMessage.CallFailed(request.callId, hadNoEffect))

            val failure = failureOf(call)
            if (hadNoEffect) assertIs<StoreException.Unavailable>(failure) else assertIs<StoreException.OutcomeUnknown>(failure)
        }
    }

    @Test
    fun `a lost answer leaves the step unknown and a late answer cannot end the next call`() {
        val first = replica.advance(replacement)
        val lost = awaitRequest<ReplicaMessage.MembersRequest>()
        repeat(8) {
            assertFalse(first.isDone)
            replicate(commitIndex = 0)
            loop.runFor(1_000)
        }

        assertIs<StoreException.OutcomeUnknown>(failureOf(first))
        assertEquals(emptyList(), sent)

        val second = replica.advance(replacement)
        val current = awaitRequest<ReplicaMessage.MembersRequest>()
        answer(ReplicaMessage.MembersAnswer(lost.callId, MembersStep.Done(end = null)))
        assertFalse(second.isDone)

        val wait = MembersStep.Wait("n4 does not have the data yet")
        answer(ReplicaMessage.MembersAnswer(current.callId, wait))
        assertEquals(wait, second.join())
    }

    @Test
    fun `a follower refuses a request it receives to take the next step`() {
        replica.receive("n3", ReplicaMessage.MembersRequest(1, replacement, membersIndex = 0))
        loop.runFor(10)

        assertEquals(listOf<ReplicaMessage>(ReplicaMessage.CallFailed(1, hadNoEffect = true)), sent)
    }

    private fun failureOf(call: CompletableFuture<*>): Throwable? = call.handle { _, failure -> failure }.getNow(null)
}
