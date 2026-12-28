package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.raft.ReplacementStep
import com.dashbrains.stoneforge.simulation.EventLoop
import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeList
import io.microraft.executor.RaftNodeExecutor
import java.util.concurrent.CompletableFuture
import java.util.concurrent.RejectedExecutionException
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
    private val cluster = FakeRange(KeyRange.CLUSTER)
    private val first = FakeRange(KeyRange.ALL)
    private var ranges = listOf(cluster, first)
    private var nodes = nodeList(active = setOf("self", "dead", "current"), removed = setOf("former"))

    /** The nodes that left the list, and the answers to the next attempts if they fail. */
    private val removed = mutableListOf<String>()
    private val removalFailures = ArrayDeque<StoreException>()
    private var isStopping = false
    private var isShutDown = false
    private val problems = ArrayDeque<String>()
    private val replacement = NodeReplacement(
        nodeId = "self",
        founders = setOf("self", "dead", "founder"),
        nodes = { nodes },
        ranges = { ranges.map { it.range } },
        advance = { id, _ -> ranges.single { it.range.id == id }.advance() },
        problemWith = { CompletableFuture.completedFuture(problems.removeFirstOrNull()) },
        remove = { id ->
            assertTrue(calls.toSet() == ranges.filterNot { it == cluster }.map { it.range.id }.toSet(), "the node leaves the list before the ranges")
            removalFailures.removeFirstOrNull()?.let { CompletableFuture.failedFuture<Unit>(it) } ?: CompletableFuture.completedFuture(Unit).also { removed += id }
        },
        isStopping = { isStopping },
        executor = object : RaftNodeExecutor {
            override fun execute(task: Runnable) {
                if (isShutDown) throw RejectedExecutionException()
                loop.after(0, task::run)
            }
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
                "range 0: complete",
                "range 1: new does not have the data yet",
                "range 1: waiting for the range to be available",
                "range 1: waiting to confirm the last step",
                "range 1: only one voter answers",
                "range 1: added new as a learner",
                "range 1: removed dead",
                "range 1: promoted new to voter",
                "range 1: complete",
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

    /** The reports still show the bounds from before the split, but the leader knows better. */
    @Test
    fun `waits to hear of a range that a split has cut off`() {
        val later = FakeRange(KeyRange(2, Bytes.ofUtf8("z"), null))
        val split = FakeRange(KeyRange(90, Bytes.ofUtf8("m"), later.range.start))
        val updates = mutableListOf<String>()
        first.answer(ReplacementStep.Done(end = split.range.start))
        ranges = listOf(cluster, first, later)

        val result = start { updates += it }
        loop.runFor(10_000)
        assertFalse(result.isDone)
        assertEquals("waiting to hear of every range of the cluster", updates.last())
        assertEquals(emptyList(), removed)

        ranges = listOf(cluster, first, split, later)
        loop.runFor(1_000)

        assertEquals(listOf(1L, 2L, 90L), calls)
        result.join()
    }

    @Test
    fun `waits to hear of the range with the list of nodes and of the last keys`() {
        val upper = FakeRange(KeyRange(2, Bytes.ofUtf8("m"), null))
        val lower = FakeRange(KeyRange(1, Bytes.EMPTY, upper.range.start))
        ranges = listOf(lower, upper)
        val result = start()
        loop.runFor(5_000)
        assertFalse(result.isDone, "nobody looked at the list of nodes")

        ranges = listOf(cluster, lower, upper)
        loop.runFor(1_000)
        result.join()

        ranges = listOf(cluster, lower)
        val second = start()
        loop.runFor(5_000)
        assertFalse(second.isDone, "nobody looked at the last keys")
    }

    /** The end that its leader gave then lies behind the start of the next range. */
    @Test
    fun `a range that is split after it was finished leaves no gap`() {
        val middle = FakeRange(KeyRange(2, Bytes.ofUtf8("g"), Bytes.ofUtf8("m")))
        val inFlight = CompletableFuture<ReplacementStep>()
        middle.steps += inFlight
        ranges = listOf(cluster, first, middle)
        val result = start()
        loop.runFor(1_000)
        inFlight.complete(ReplacementStep.Done(middle.range.end))
        loop.runFor(0)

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
        assertEquals(firstUpdates.drop(1), otherUpdates, "the second caller does not know what the replacement waits for")
        assertEquals(4, firstUpdates.size)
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
        assertEquals(listOf("new does not answer at new.example:7000", "range 0: complete", "range 1: complete", "removed dead from the list of nodes"), updates)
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
        val waits = listOf("cluster range: waiting for the range to be available", "cluster range: waiting to confirm the last step")
        assertEquals(waits + "removed dead from the list of nodes", updates.drop(2))
    }

    /** The callback runs inside the second call. It waits for a thread that needs the same lock. */
    @Test
    fun `a caller that joins during the shutdown ends the others without holding the lock`() {
        val first = start()
        val fromCallback = first.handle { _, _ -> CompletableFuture.runAsync(replacement::close).get(5, TimeUnit.SECONDS) }
        isShutDown = true

        val second = start()

        assertIs<StoreException.Unavailable>(failureOf(first))
        assertIs<StoreException.Unavailable>(failureOf(second))
        assertFalse(fromCallback.isCompletedExceptionally, "the lock was held")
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

    private inner class FakeRange(val range: KeyRange) {
        val steps = ArrayDeque<CompletableFuture<ReplacementStep>>()

        fun answer(step: ReplacementStep) {
            steps += CompletableFuture.completedFuture(step)
        }

        fun fail(failure: StoreException) {
            steps += CompletableFuture.failedFuture<ReplacementStep>(failure)
        }

        fun advance(): CompletableFuture<ReplacementStep> {
            if (!range.isCluster) calls += range.id
            return steps.removeFirstOrNull() ?: CompletableFuture.completedFuture(ReplacementStep.Done(range.end))
        }
    }
}
