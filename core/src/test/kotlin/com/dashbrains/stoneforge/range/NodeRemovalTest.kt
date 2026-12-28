package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.simulation.EventLoop
import com.dashbrains.stoneforge.storage.ClusterNode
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
    private val removal = NodeRemoval(
        ownId = "local",
        copies = 3,
        nodes = { list },
        ranges = { emptyList() },
        leave = { id ->
            requests += id
            setState(NodeState.LEAVING)
            CompletableFuture.completedFuture(list)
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
        assertContains(messages.single(), "waiting for range leaders")

        setState(NodeState.REMOVED)
        loop.runFor(250)
        assertEquals(Unit, repeated.join())
        assertEquals("removed old from the list of nodes", messages.last())
        assertEquals(2, messages.size)
        assertEquals(listOf(old.id), requests)
    }

    @Test
    fun `closing the caller fails the wait and leaves the request in the list`() {
        val result = removal.start(old.id) {}
        removal.close()

        assertIs<StoreException.Unavailable>(result.handle { _, failure -> failure }.join())
        assertEquals(NodeState.LEAVING, list[old.id]?.state)
    }

    private fun setState(state: NodeState) {
        list = NodeList(list.version + 1, mapOf(old.id to old.copy(state = state)))
    }
}
