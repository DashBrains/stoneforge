package com.dashbrains.stoneforge

import com.dashbrains.stoneforge.network.localAddresses
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SpreadToNewNodeTest {
    @TempDir
    lateinit var directory: Path

    private val addresses = localAddresses(listOf("n1", "n2", "n3", "n4"))
    private val founders = addresses - "n4"
    private val keys = listOf("a", "e", "k", "p", "u").map(Bytes::ofUtf8)
    private val running = mutableMapOf<String, StoneforgeNode>()

    @AfterTest
    fun close() = running.values.forEach(StoneforgeNode::close)

    @Test
    fun `a node that joins gets its part of the data without any call`() {
        for (id in founders.keys) start(NodeOptions(id, founders, directory.resolve(id), splitKeys = listOf("d", "h", "m", "s").map(Bytes::ofUtf8)))
        for (key in keys) assertEquals(WriteResult.Applied, answer(running.getValue("n1").put(key, key)))

        val new = start(NodeOptions("n4", mapOf("n4" to addresses.getValue("n4")), directory.resolve("n4"), joinThrough = addresses.getValue("n1")))

        // Five ranges and the internal one make 18 copies, so each of the four nodes gets four or five. One of them can be internal.
        await { copies().values.all { it in 3..5 } && copies().values.sum() == 15 }
        assertTrue(running.values.none { it.stopped.isDone })

        val own = keys.filter { key -> new.replicas.ranges.any { !it.isCluster && key in it } }
        assertTrue(own.size >= 3, "$own")
        for (key in own) assertEquals(key, answer(new.get(key, Consistency.EVENTUAL)))

        // The data survives the loss of a node that had all of it before.
        running.remove("n2")?.close()
        for (key in keys) {
            assertEquals(WriteResult.Applied, answer(new.put(key, Bytes.ofUtf8("later"))))
            assertEquals(Bytes.ofUtf8("later"), answer(new.get(key)))
        }
    }

    /** Counts the ranges, without the internal one, for which each node votes with all of their data. */
    private fun copies(): Map<String, Int> =
        running.mapValues { (id, node) -> node.replicas.all.count { id in it.committedMembers.votingNodeIds && it.canServe } }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "the copies did not spread: ${copies()}" }
            Thread.sleep(50)
        }
    }

    private fun start(options: NodeOptions): StoneforgeNode = StoneforgeNode.start(options).also { running[options.nodeId] = it }

    private fun <T> answer(future: CompletableFuture<T>): T = future.get(20, TimeUnit.SECONDS)
}
