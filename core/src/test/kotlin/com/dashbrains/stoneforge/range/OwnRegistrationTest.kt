package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.simulation.EventLoop
import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.NodeList
import com.dashbrains.stoneforge.storage.NodeState
import io.microraft.executor.RaftNodeExecutor
import java.net.InetSocketAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals

class OwnRegistrationTest {

    private val loop = EventLoop()
    private val own = node("n1", 7001)
    private var list = NodeList.EMPTY
    private val asked = mutableListOf<String>()

    /** Answers one request. Without any left, a request never ends. */
    private val answers = ArrayDeque<CompletableFuture<NodeList>>()
    private val registration = OwnRegistration(
        own,
        nodes = { list },
        register = { ask("itself") },
        askNode = { id, _ -> ask(id) },
        onNodeList = { list = it },
        executor = object : RaftNodeExecutor {
            override fun execute(task: Runnable) = loop.after(0, task::run)
            override fun submit(task: Runnable) = execute(task)
            override fun schedule(task: Runnable, delay: Long, timeUnit: TimeUnit) = loop.after(timeUnit.toMillis(delay), task::run)
        },
    )

    @Test
    fun `a node without a record registers through its own replica until it has one`() {
        repeat(2) { answers += CompletableFuture.failedFuture<NodeList>(StoreException.Unavailable()) }
        answers += CompletableFuture.completedFuture(listOf(3, own))
        registration.start()
        loop.runFor(10_000)

        assertEquals(listOf("itself", "itself"), asked.take(2))
        assertEquals(3, asked.size, "the record does not change anymore")
    }

    /** The leader still answers to the old address, so the node cannot store the new one alone. */
    @Test
    fun `a node with a new address asks the others in turn and then itself`() {
        list = listOf(3, node("n1", 7000), node("n2", 7002), node("n3", 7003), node("gone", 7004).copy(state = NodeState.REMOVED))
        repeat(4) { answers += CompletableFuture.failedFuture<NodeList>(StoreException.Unavailable()) }
        registration.start()
        loop.runFor(10_000)

        assertEquals(listOf("n2", "n3", "itself", "n2", "n3"), asked, "only one request at a time can wait")
    }

    @Test
    fun `a late write of an old address is put right`() {
        list = listOf(3, own)
        registration.start()
        loop.runFor(5_000)
        assertEquals(emptyList(), asked)

        list = listOf(4, node("n1", 7000), node("n2", 7002))
        answers += CompletableFuture.completedFuture(listOf(5, own, node("n2", 7002)))
        loop.runFor(5_000)

        assertEquals(1, asked.size)
    }

    @Test
    fun `asks nobody after it was closed`() {
        registration.start()
        registration.close()
        loop.runFor(5_000)

        assertEquals(emptyList(), asked)
    }

    private fun ask(id: String): CompletableFuture<NodeList> {
        asked += id

        val answer = answers.removeFirstOrNull() ?: return CompletableFuture()
        // The registry tells the node what it read before it returns.
        if (id == "itself" && !answer.isCompletedExceptionally) list = answer.join()

        return answer
    }

    private fun listOf(version: Long, vararg nodes: ClusterNode) = NodeList(version, nodes.associateBy(ClusterNode::id))

    private fun node(id: String, port: Int) = ClusterNode(id, InetSocketAddress.createUnresolved("localhost", port), instanceId = 1)
}
