package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.raft.MembersPlan
import com.dashbrains.stoneforge.raft.MembersStep
import com.dashbrains.stoneforge.raft.Move
import com.dashbrains.stoneforge.simulation.EventLoop
import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.NodeList
import com.dashbrains.stoneforge.storage.NodeState
import io.microraft.executor.RaftNodeExecutor
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class RangeChangesTest {
    private val loop = EventLoop()
    private val calls = mutableListOf<Call>()
    private var problem: String? = null
    private var failure: Throwable? = null
    private var checks = 0
    private var stopping = false
    private var rejectSchedule = false
    private var nodes = NodeList(
        1,
        listOf(ClusterNode("to", null, 1), ClusterNode("other", null, 2), ClusterNode("removed", null, 3, state = NodeState.REMOVED))
            .associateBy(ClusterNode::id),
    )
    private val changes = RangeChanges(
        nodes = { nodes },
        advance = { id, plan -> Call(id, plan).also(calls::add).answer },
        problemWith = {
            checks++
            failure?.let { CompletableFuture.failedFuture(it) } ?: CompletableFuture.completedFuture(problem)
        },
        isStopping = { stopping },
        executor = object : RaftNodeExecutor {
            override fun execute(task: Runnable) = loop.after(0, task::run)
            override fun submit(task: Runnable) = execute(task)
            override fun schedule(task: Runnable, delay: Long, timeUnit: TimeUnit) {
                if (rejectSchedule) throw RejectedExecutionException()
                loop.after(timeUnit.toMillis(delay), task::run)
            }
        },
        clock = loop.clock,
    )

    @Test
    fun `a move waits to retry when the range is unavailable or the last step is unknown`() {
        val result = changes.start(1, Move("from", "to"))
        loop.runFor(0)

        calls.single().answer.completeExceptionally(StoreException.Unavailable())
        loop.runFor(249)
        assertEquals(1, calls.size)
        loop.runFor(1)
        calls.last().answer.completeExceptionally(StoreException.OutcomeUnknown())
        loop.runFor(249)
        assertEquals(2, calls.size)
        loop.runFor(1)
        calls.last().answer.complete(MembersStep.Wait("waiting for the destination"))
        loop.runFor(249)
        assertEquals(3, calls.size)
        loop.runFor(1)
        calls.last().answer.complete(MembersStep.AddLearner("to"))
        loop.runFor(0)
        assertEquals(5, calls.size)
        assertFalse(result.isDone)

        assertTrue(calls.all { it.rangeId == 1L && it.plan == Move("from", "to") })
        calls.last().answer.complete(MembersStep.Done(end = null))
        loop.runFor(0)
        assertEquals(MembersStep.Done(end = null), result.join())
    }

    @Test
    fun `identical calls share the steps and conflicting calls fail`() {
        val first = changes.start(1, Move("from", "to"))
        val joined = changes.start(1, Move("from", "to"))
        assertIs<IllegalArgumentException>(failureOf(changes.start(1, Move("from", "other"))))
        assertIs<IllegalArgumentException>(failureOf(changes.start(1, Move("other", "to"))))

        loop.runFor(0)
        calls.single().answer.complete(MembersStep.Done(end = null))
        loop.runFor(0)
        assertEquals(MembersStep.Done(end = null), first.join())
        assertEquals(MembersStep.Done(end = null), joined.join())
    }

    @Test
    fun `a refusal fails every caller with its reason`() {
        val result = changes.start(1, Move("from", "to"))
        val joined = changes.start(1, Move("from", "to"))
        loop.runFor(0)
        calls.single().answer.complete(MembersStep.Refused("the source does not vote"))
        loop.runFor(1_000)

        for (caller in listOf(result, joined)) {
            assertEquals("the source does not vote", assertIs<IllegalArgumentException>(failureOf(caller)).message)
        }
        assertEquals(1, calls.size)
    }

    @Test
    fun `cancelling all callers stops the move after its outstanding step`() {
        val first = changes.start(1, Move("from", "to"))
        val joined = changes.start(1, Move("from", "to"))
        loop.runFor(0)
        assertTrue(first.cancel(false))
        assertTrue(joined.cancel(false))
        assertIs<IllegalArgumentException>(failureOf(changes.start(1, Move("from", "other"))))

        calls.single().answer.complete(MembersStep.AddLearner("to"))
        loop.runFor(1_000)
        assertEquals(1, calls.size)

        val later = changes.start(1, Move("from", "other"))
        loop.runFor(0)
        assertEquals(Move("from", "other"), calls.last().plan)
        calls.last().answer.complete(MembersStep.Done(end = null))
        loop.runFor(0)
        assertEquals(MembersStep.Done(end = null), later.join())
    }

    @Test
    fun `cancelling one caller lets the joined caller finish`() {
        val first = changes.start(1, Move("from", "to"))
        val joined = changes.start(1, Move("from", "to"))
        loop.runFor(0)
        first.cancel(false)
        calls.single().answer.complete(MembersStep.AddLearner("to"))
        loop.runFor(0)
        assertEquals(2, calls.size)
        calls.last().answer.complete(MembersStep.Done(end = null))
        loop.runFor(0)
        assertEquals(MembersStep.Done(end = null), joined.join())
    }

    @Test
    fun `stopping fails every caller while a step is still outstanding`() {
        val first = changes.start(1, Move("from", "to"))
        val joined = changes.start(1, Move("from", "to"))
        loop.runFor(0)
        changes.close()

        assertIs<StoreException.Unavailable>(failureOf(first))
        assertIs<StoreException.Unavailable>(failureOf(joined))
        assertIs<StoreException.Unavailable>(failureOf(changes.start(2, Move("from", "to"))))
        calls.single().answer.complete(MembersStep.Promote("to"))
        loop.runFor(1_000)
        assertEquals(1, calls.size)
    }

    @Test
    fun `a node that starts stopping or rejects the retry fails the move`() {
        val stopped = changes.start(1, Move("from", "to"))
        loop.runFor(0)
        stopping = true
        calls.single().answer.complete(MembersStep.Done(end = null))
        loop.runFor(0)
        assertIs<StoreException.Unavailable>(failureOf(stopped))

        stopping = false
        rejectSchedule = true
        val rejected = changes.start(1, Move("from", "to"))
        loop.runFor(0)
        calls.last().answer.complete(MembersStep.Wait("the destination is behind"))
        loop.runFor(0)
        assertIs<RejectedExecutionException>(assertIs<StoreException.Unavailable>(failureOf(rejected)).cause)
    }

    @Test
    fun `a stalled range does not delay a move of another range`() {
        val stalled = changes.start(1, Move("from", "to"))
        val other = changes.start(2, Move("from", "to"))
        loop.runFor(0)
        assertEquals(listOf(1L, 2L), calls.map(Call::rangeId))

        calls.last().answer.complete(MembersStep.Done(end = null))
        loop.runFor(0)
        assertEquals(MembersStep.Done(end = null), other.join())
        assertFalse(stalled.isDone)
    }

    @Test
    fun `only an active destination is checked for readiness and retried if needed`() {
        for (id in listOf("unknown", "removed")) assertIs<IllegalArgumentException>(failureOf(changes.start(1, Move("from", id))))
        problem = "the destination does not answer"
        val result = changes.start(1, Move("from", "to"))
        loop.runFor(999)

        assertEquals(1, checks)
        assertTrue(calls.isEmpty())
        assertFalse(result.isDone)

        problem = null
        loop.runFor(1)
        calls.single().answer.complete(MembersStep.Done(end = null))
        loop.runFor(0)
        assertEquals(MembersStep.Done(end = null), result.join())
        assertEquals(2, checks)
    }

    @Test
    fun `a leaving node cannot be the target of another change`() {
        markTargetLeaving()

        assertIs<IllegalArgumentException>(failureOf(changes.start(1, Move("from", "to"))))
        loop.runFor(0)

        assertEquals(0, checks)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun `a change stops before its next step if the target starts leaving`() {
        val move = Move("from", "to")
        val result = changes.start(1, move)
        loop.runFor(0)
        markTargetLeaving()

        assertIs<IllegalArgumentException>(failureOf(changes.start(1, move)))
        calls.single().answer.complete(MembersStep.AddLearner("to"))
        loop.runFor(1_000)

        assertIs<IllegalArgumentException>(failureOf(result))
        assertEquals(1, calls.size)
    }

    private fun markTargetLeaving() {
        val target = nodes.nodes.getValue("to").copy(state = NodeState.LEAVING)
        nodes = NodeList(2, nodes.nodes + ("to" to target))
    }

    /** Another call can replace it while the move runs. The move would otherwise add it to the range again and again. */
    @Test
    fun `the destination is checked before every step`() {
        val result = changes.start(1, Move("from", "to"))
        loop.runFor(0)
        problem = "the destination does not answer"
        calls.single().answer.complete(MembersStep.AddLearner("to"))
        loop.runFor(5_000)
        assertEquals(1, calls.size)
        assertFalse(result.isDone)

        failure = IllegalArgumentException("the destination was removed from the cluster")
        loop.runFor(1_000)
        assertEquals("the destination was removed from the cluster", assertIs<IllegalArgumentException>(failureOf(result)).message)
        assertEquals(1, calls.size)
    }

    private fun failureOf(result: CompletableFuture<MembersStep.Done>): Throwable? {
        assertTrue(result.isDone)

        return assertFailsWith<CompletionException> { result.join() }.cause
    }

    private data class Call(
        val rangeId: Long,
        val plan: MembersPlan,
        val answer: CompletableFuture<MembersStep> = CompletableFuture(),
    )
}
