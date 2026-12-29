package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.simulation.EventLoop
import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeList
import com.dashbrains.stoneforge.storage.NodeState
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class NodeRemovalTest {
    private val loop = EventLoop()
    private val old = ClusterNode("old", null, 1)
    private var list = NodeList(1, mapOf(old.id to old))
    private val requests = mutableListOf<String>()
    private var ranges = emptyList<RangeHolding>()
    private var reachable = setOf("b", "c")
    private var leaveFailure: Exception? = null
    private val removal = NodeRemoval(
        ownId = "local",
        copies = 3,
        nodes = { list },
        reachable = { reachable },
        ranges = { ranges },
        leave = { id ->
            requests += id
            if (leaveFailure == null) setState(NodeState.LEAVING)
            leaveFailure?.let { CompletableFuture.failedFuture(it) } ?: CompletableFuture.completedFuture(list)
        },
        isStopping = { false },
        executor = loop.executor(),
        clock = loop.clock,
    )

    @Test
    fun `a node refuses to remove itself`() {
        val failure = removal.start("local") {}.handle { _, cause -> cause }.join()

        assertContains(assertIs<IllegalArgumentException>(failure).message.orEmpty(), "ask another node")
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `an already removed node completes without changing the list`() {
        setState(NodeState.REMOVED)

        val messages = mutableListOf<String>()
        assertTrue(removal.start(old.id, messages::add).isDone)
        assertTrue(messages.isEmpty())
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `cancelling only ends the wait and retrying reports changes once`() {
        val first = removal.start(old.id) {}
        assertTrue(first.cancel(false))
        assertEquals(NodeState.LEAVING, list[old.id]?.state)

        val messages = mutableListOf<String>()
        val repeated = removal.start(old.id, messages::add)
        loop.runFor(2_000)
        assertFalse(repeated.isDone)
        assertEquals(1, messages.size)
        assertEquals("waiting for reports about all ranges", messages.single())

        setState(NodeState.REMOVED)
        loop.runFor(250)
        assertEquals(Unit, repeated.join())
        assertEquals("removed old from the list of nodes", messages.last())
        assertEquals(2, messages.size)
        assertEquals(listOf(old.id), requests)
    }

    @Test
    fun `the progress counts the ranges that are not done and says if a node is missing`() {
        val messages = mutableListOf<String>()
        ranges = listOf(holding(KeyRange.CLUSTER, "local", "b", "old"), holding(KeyRange.ALL, "local", "b", "old"))
        removal.start(old.id, messages::add)
        loop.runFor(1_000)
        assertEquals("ranges that still have to give up old or complete their copies: 2", messages.last())

        reachable = setOf("b")
        loop.runFor(1_000)
        assertEquals("each range needs 3 running nodes, but only 2 remain. Start another node to go on", messages.last())

        reachable = setOf("b", "c")
        ranges = listOf(holding(KeyRange.CLUSTER, "local", "b", "c"), holding(KeyRange.ALL, "local", "b"))
        loop.runFor(1_000)
        assertEquals("ranges that still have to give up old or complete their copies: 1", messages.last())

        ranges = listOf(holding(KeyRange.CLUSTER, "local", "b", "c"), holding(KeyRange.ALL, "local", "b", "c"))
        loop.runFor(1_000)
        assertEquals("waiting for the leaders of the ranges to confirm that old has none", messages.last())
    }

    /** The planner does nothing then, because it could be cut off itself. */
    @Test
    fun `the progress says if most of the nodes do not run`() {
        val messages = mutableListOf<String>()
        ranges = listOf(holding(KeyRange.CLUSTER, "local", "b", "old"), holding(KeyRange.ALL, "local", "b", "old"))
        removal.start(old.id, messages::add)
        val dead = listOf("x", "y", "z").map { ClusterNode(it, null, 3) }
        list = NodeList(list.version + 1, list.nodes + dead.associateBy(ClusterNode::id))
        loop.runFor(1_000)

        assertEquals("only 3 of 6 nodes run. Start or remove the others to go on", messages.last())
    }

    @Test
    fun `a request with an unknown outcome ends the wait`() {
        leaveFailure = StoreException.OutcomeUnknown()

        assertIs<StoreException.OutcomeUnknown>(removal.start(old.id) {}.handle { _, failure -> failure }.join())
    }

    @Test
    fun `closing the caller fails the wait and leaves the request in the list`() {
        val result = removal.start(old.id) {}
        removal.close()

        assertIs<StoreException.Unavailable>(result.handle { _, failure -> failure }.join())
        assertEquals(NodeState.LEAVING, list[old.id]?.state)
    }

    private fun setState(state: NodeState) {
        val others = listOf("local", "b", "c").map { ClusterNode(it, null, 2) }
        list = NodeList(list.version + 1, (others + old.copy(state = state)).associateBy(ClusterNode::id))
    }
}
