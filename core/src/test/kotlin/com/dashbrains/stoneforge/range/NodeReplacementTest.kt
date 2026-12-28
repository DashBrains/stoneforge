package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.raft.Replacement
import com.dashbrains.stoneforge.raft.ReplacementRange
import com.dashbrains.stoneforge.raft.ReplacementStep
import com.dashbrains.stoneforge.simulation.EventLoop
import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeList
import io.microraft.executor.RaftNodeExecutor
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class NodeReplacementTest {
    private val loop = EventLoop()
    private val calls = mutableListOf<Long>()
    private val first = FakeRange(KeyRange.ALL)
    private var ranges = listOf(first)
    private var nodes = nodeList(active = setOf("self", "dead", "current"), removed = setOf("former"))

    /** The nodes that left the list, and the answers to the next attempts if they fail. */
    private val removed = mutableListOf<String>()
    private val removalFailures = ArrayDeque<StoreException>()
    private var isStopping = false
    private val problems = ArrayDeque<String>()
    private val replacement = NodeReplacement(
        nodeId = "self",
        founders = setOf("self", "dead", "founder"),
        nodes = { nodes },
        ranges = { ranges },
        problemWith = { CompletableFuture.completedFuture(problems.removeFirstOrNull()) },
        remove = { id ->
            assertTrue(calls.size >= ranges.size, "the node leaves the list before the ranges")
            removalFailures.removeFirstOrNull()?.let { CompletableFuture.failedFuture<Unit>(it) } ?: CompletableFuture.completedFuture(Unit).also { removed += id }
        },
        isStopping = { isStopping },
        executor = object : RaftNodeExecutor {
            override fun execute(task: Runnable) = loop.after(0, task::run)
            override fun submit(task: Runnable) = execute(task)
            override fun schedule(task: Runnable, delay: Long, timeUnit: TimeUnit) = loop.after(timeUnit.toMillis(delay), task::run)
        },
        clock = loop.clock,
    )

    @Test
    fun `waits before repeating each transient answer and reports only changes`() {
        first.answer(ReplacementStep.Wait("new does not have the data yet"))
        first.answer(ReplacementStep.Wait("new does not have the data yet"))
        first.fail(StoreException.Unavailable())
        first.fail(StoreException.Unavailable())
        first.fail(StoreException.OutcomeUnknown())
        first.answer(ReplacementStep.Wait("only one voter answers"))
        first.answer(ReplacementStep.AddLearner("new"))
        first.answer(ReplacementStep.Remove("dead"))
        first.answer(ReplacementStep.Promote("new"))
        val updates = mutableListOf<String>()
        val result = start {
            updates += it
            error("a listener can fail")
        }

        repeat(6) { attempt ->
            assertTrue(loop.runUntil(1_000) { calls.size == attempt + 1 })
            loop.runFor(0)
            assertFalse(result.isDone)
            assertEquals(attempt + 1, calls.size, "attempts must pause")
        }
        assertTrue(loop.runUntil(1_000, result::isDone))
        result.join()

        assertEquals(
            listOf(
                "range 1: new does not have the data yet",
                "range 1: waiting for the range to be available",
                "range 1: waiting to confirm the last step",
                "range 1: only one voter answers",
                "range 1: added new as a learner",
                "range 1: removed dead",
                "range 1: promoted new to voter",
                "range 1: replacement is done",
                "removed dead from the list of nodes",
            ),
            updates,
        )
        assertEquals(10, calls.size)
    }

    @Test
    fun `a refused step ends the replacement with its reason`() {
        first.answer(ReplacementStep.Refused("both nodes already vote"))
        val result = start()
        loop.runFor(1_000)

        assertEquals("both nodes already vote", assertIs<IllegalArgumentException>(failureOf(result)).message)
        assertEquals(listOf(1L), calls)
    }

    @Test
    fun `waits for a committed split before choosing the next range in key order`() {
        val later = FakeRange(KeyRange(2, Bytes.ofUtf8("z"), null))
        val split = FakeRange(KeyRange(90, Bytes.ofUtf8("m"), later.range.start))
        val catchingUp = CompletableFuture<Unit>()
        first.catchUps += CompletableFuture.failedFuture<Unit>(StoreException.Unavailable())
        first.catchUps += catchingUp
        ranges = listOf(first, later)

        val result = start()
        loop.runFor(1_000)
        assertFalse(result.isDone)
        assertEquals(listOf(1L), calls)

        ranges = listOf(first, split, later)
        catchingUp.complete(Unit)
        loop.runFor(0)

        assertEquals(listOf(1L, 90L, 2L), calls)
        result.join()
    }

    @Test
    fun `cancellation stops after the current step and a later call can continue`() {
        val inFlight = CompletableFuture<ReplacementStep>()
        first.steps += inFlight
        val result = start()
        loop.runFor(0)
        assertTrue(result.cancel(false))
        assertFalse(inFlight.isCancelled)

        inFlight.complete(ReplacementStep.AddLearner("new"))
        loop.runFor(1_000)
        assertEquals(listOf(1L), calls)

        val resumed = start()
        loop.runFor(0)
        resumed.join()
        assertEquals(listOf(1L, 1L), calls)
    }

    @Test
    fun `close fails the replacement even while a step is still in flight`() {
        val inFlight = CompletableFuture<ReplacementStep>()
        first.steps += inFlight
        val result = start()
        loop.runFor(0)

        replacement.close()
        assertIs<StoreException.Unavailable>(failureOf(result))
        assertIs<StoreException.Unavailable>(failureOf(start()))

        inFlight.complete(ReplacementStep.Wait("new does not have the data yet"))
        loop.runFor(1_000)
        assertEquals(listOf(1L), calls)
    }

    @Test
    fun `a stopping node fails a pending retry`() {
        first.answer(ReplacementStep.Wait("new does not have the data yet"))
        val result = start()
        loop.runFor(0)

        isStopping = true
        loop.runFor(1_000)

        assertIs<StoreException.Unavailable>(failureOf(result))
        assertEquals(listOf(1L), calls)
    }

    @Test
    fun `refuses to replace itself or make itself the new node`() {
        assertRefused("self", "new", "cannot replace itself")
        assertRefused("dead", "self", "cannot take the place")
        assertRefused("dead", " ", "needs an ID")
    }

    @Test
    fun `refuses the same ID for both nodes`() {
        assertRefused("dead", "dead", "must differ")
    }

    @Test
    fun `refuses an unknown dead node`() {
        assertRefused("typo", "new", "is unknown")
    }

    @Test
    fun `refuses a new ID that was a founder or was met before and is absent now`() {
        assertRefused("dead", "founder", "was a member before")
        assertRefused("dead", "former", "was a member before")
    }

    @Test
    fun `accepts a repeat after the dead node leaves and the new node has joined`() {
        nodes = nodeList(active = setOf("self", "current"), removed = setOf("former"))
        for (dead in listOf("dead", "former")) {
            val result = replacement.start(dead, "current") {}
            loop.runFor(0)
            result.join()
        }
        assertEquals(listOf(1L, 1L), calls)
    }

    @Test
    fun `joins an identical call while refusing a different replacement`() {
        first.answer(ReplacementStep.Wait("new does not have the data yet"))
        val firstUpdates = mutableListOf<String>()
        val otherUpdates = mutableListOf<String>()
        val result = start { firstUpdates += it }
        loop.runFor(0)
        val other = start { otherUpdates += it }
        assertRefused("dead", "other", "another replacement is already running")
        loop.runFor(1_000)

        result.join()
        other.join()
        assertEquals(firstUpdates, otherUpdates, "the second caller does not know what the replacement waits for")
        assertEquals(3, firstUpdates.size)
        assertEquals(listOf(1L, 1L), calls)
    }

    @Test
    fun `the replacement goes on while one of its callers still waits`() {
        repeat(3) { first.answer(ReplacementStep.Wait("new does not have the data yet")) }
        val gone = start()
        val staying = start()
        loop.runFor(0)

        gone.cancel(false)
        loop.runFor(2_000)

        staying.join()
        assertEquals(4, calls.size)
    }

    @Test
    fun `adds nothing before the new node is ready`() {
        problems += listOf("new does not answer at new.example:7000", "new does not answer at new.example:7000")
        val updates = mutableListOf<String>()
        val result = start { updates += it }

        loop.runFor(1_500)
        assertEquals(emptyList(), calls)
        loop.runFor(1_000)

        result.join()
        assertEquals(listOf("new does not answer at new.example:7000", "range 1: replacement is done", "removed dead from the list of nodes"), updates)
    }

    /** An earlier new node can have died after it had taken over some of the ranges. */
    @Test
    fun `fails after the last range if another node has taken the place in one of them`() {
        val later = FakeRange(KeyRange(2, Bytes.ofUtf8("z"), null))
        first.answer(ReplacementStep.NotReplaced(setOf("self", "current", "earlier")))
        ranges = listOf(first, later)

        val result = start()
        loop.runFor(1_000)

        assertEquals(listOf(1L, 2L), calls)
        val message = checkNotNull(assertIs<IllegalStateException>(failureOf(result)).message)
        assertContains(message, "new did not take over 1 of 2 ranges")
        assertContains(message, "range 1 by [self, current, earlier]")
        assertEquals(listOf("dead"), removed, "no range has the dead node anymore")
    }

    @Test
    fun `the dead node leaves the list at the end, also if that takes several attempts`() {
        removalFailures += listOf(StoreException.Unavailable(), StoreException.OutcomeUnknown())
        val updates = mutableListOf<String>()
        val result = start { updates += it }

        loop.runFor(0)
        assertFalse(result.isDone)
        loop.runFor(1_000)

        result.join()
        assertEquals(listOf("dead"), removed)
        val waits = listOf("list of nodes: waiting for the range to be available", "list of nodes: waiting to confirm the last step")
        assertEquals(waits + "removed dead from the list of nodes", updates.drop(1))
    }

    private fun start(onProgress: (String) -> Unit = {}) = replacement.start("dead", "new", onProgress)

    private fun assertRefused(old: String, new: String, reason: String) {
        val result = replacement.start(old, new) {}
        loop.runFor(0)

        val refusal = assertIs<IllegalArgumentException>(failureOf(result))
        assertContains(checkNotNull(refusal.message), reason)
    }

    private fun nodeList(active: Set<String>, removed: Set<String>) =
        NodeList(1, (active + removed).associateWith { ClusterNode(it, address = null, instanceId = 1, isRemoved = it in removed) })

    private fun failureOf(result: CompletableFuture<Unit>): Throwable? = result.handle { _, failure -> failure }.getNow(null)

    private inner class FakeRange(override val range: KeyRange) : ReplacementRange {
        val steps = ArrayDeque<CompletableFuture<ReplacementStep>>()
        val catchUps = ArrayDeque<CompletableFuture<Unit>>()

        fun answer(step: ReplacementStep) {
            steps += CompletableFuture.completedFuture(step)
        }

        fun fail(failure: StoreException) {
            steps += CompletableFuture.failedFuture<ReplacementStep>(failure)
        }

        override fun advance(replacement: Replacement): CompletableFuture<ReplacementStep> {
            calls += range.id
            return steps.removeFirstOrNull() ?: CompletableFuture.completedFuture(ReplacementStep.Done)
        }

        override fun catchUp(): CompletableFuture<Unit> = catchUps.removeFirstOrNull() ?: CompletableFuture.completedFuture(Unit)
    }
}
