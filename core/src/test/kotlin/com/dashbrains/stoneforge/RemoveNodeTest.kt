package com.dashbrains.stoneforge

import com.dashbrains.stoneforge.network.localAddresses
import com.dashbrains.stoneforge.raft.Replacement
import com.dashbrains.stoneforge.storage.NodeState
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RemoveNodeTest {
    @TempDir
    lateinit var directory: Path

    private val addresses = localAddresses(List(6) { "n${it + 1}" })
    private val running = mutableMapOf<String, StoneforgeNode>()

    @AfterTest
    fun close() = running.values.forEach(StoneforgeNode::close)

    @Test
    fun `a follower replaces a lost node across ranges and the new node survives another loss`() {
        val founders = addresses.filterKeys { it in setOf("n1", "n2", "n3") }
        for (id in founders.keys) start(NodeOptions(id, founders, directory.resolve(id), splitKeys = listOf(bytes("m"), bytes("t"))))

        val keys = listOf(bytes("a"), bytes("p"), bytes("z"))
        val value = bytes("value before replacement")
        for (key in keys) {
            assertEquals(WriteResult.Applied, answer(running.getValue("n1").put(key, value)))
            for (node in running.values) assertEquals(value, answer(node.get(key)))
        }
        awaitCondition { running.values.all { it.nodes.current.activeIds == founders.keys } }
        stop("n3")

        val newAddress = addresses.getValue("n4")
        val newNode = start(NodeOptions("n4", mapOf("n4" to newAddress), directory.resolve("n4"), joinThrough = addresses.getValue("n1")))
        val hosts = running.filterKeys { it != "n4" }
        val (hostId, host) = awaitFollower(hosts)
        val removal = host.removeNode("n3")
        awaitCondition { host.nodes.current["n3"]?.state == NodeState.LEAVING }
        replaceRanges(host, "n3", "n4")
        removal.get(60, TimeUnit.SECONDS)
        for (key in keys) assertEquals(value, answer(newNode.get(key)))

        val other = hosts.keys.single { it != hostId }
        running.getValue(other).removeNode("n3").get(30, TimeUnit.SECONDS)
        stop(other)

        val newValue = bytes("value after replacement")
        for (key in keys) {
            assertEquals(WriteResult.Applied, answer(host.put(key, newValue)))
            assertEquals(newValue, answer(newNode.get(key)))
        }
    }

    @Test
    fun `removal needs enough active nodes to keep every copy`() {
        val founders = addresses.filterKeys { it in setOf("n1", "n2", "n3") }
        for (id in founders.keys) start(NodeOptions(id, founders, directory.resolve(id)))
        val host = running.getValue("n1")
        awaitCondition { host.nodes.current.activeIds == founders.keys }

        val refusal = host.removeNode("n3").handle { _, failure -> failure }.get(10, TimeUnit.SECONDS)

        assertContains(assertIs<IllegalArgumentException>(refusal).message.orEmpty(), "needs 3 other active nodes")
        assertEquals(NodeState.ACTIVE, host.nodes.current["n3"]?.state)
    }

    /** The first part of the log names only nodes that are gone, and a node that comes back knows few of the current ones. */
    @Test
    fun `a cluster outlives every node that created it`() {
        val founders = addresses.filterKeys { it in setOf("n1", "n2", "n3") }
        for (id in founders.keys) start(NodeOptions(id, founders, directory.resolve(id)))
        // More than one message of the log holds, before the first change of the members.
        for (batch in (0 until 3_000).chunked(500)) {
            batch.map { running.getValue("n1").put(bytes("key $it"), bytes("value")) }.forEach { assertEquals(WriteResult.Applied, answer(it)) }
        }

        awaitCondition { running.values.all { it.nodes.current.activeIds == founders.keys } }
        replace("n3", "n4", host = "n2")

        stop("n1")
        start(NodeOptions("n1", founders, directory.resolve("wiped"))).stopped.get(30, TimeUnit.SECONDS)
        stop("n1")
        start(NodeOptions("n1", founders, directory.resolve("n1")))
        assertEquals(bytes("value"), answer(running.getValue("n1").get(bytes("key 1"))))

        replace("n2", "n5", host = "n1")

        // Of the nodes it knows, only n1 is left to tell it.
        start(NodeOptions("n3", founders, directory.resolve("n3"))).stopped.get(30, TimeUnit.SECONDS)
        stop("n3")

        replace("n1", "n6", host = "n4")

        stop("n5")
        val newest = running.getValue("n6")
        assertEquals(WriteResult.Applied, answer(newest.put(bytes("last"), bytes("value"))))
        for (key in listOf("key 0", "key 2999", "last")) assertEquals(bytes("value"), answer(newest.get(bytes(key))))
        assertEquals(setOf("n4", "n5", "n6"), newest.nodes.current.activeIds)

        // A node that joined needs neither the address it joined through nor the members in its settings.
        // Its own address can change while the others are a majority without it.
        start(NodeOptions("n5", mapOf("n5" to addresses.getValue("n5")), directory.resolve("n5")))
        stop("n4")
        val moved = localAddresses(listOf("n4")).getValue("n4")
        start(NodeOptions("n4", mapOf("n4" to moved), directory.resolve("n4")))
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (newest.nodes.current["n4"]?.address?.port != moved.port) {
            check(System.nanoTime() < deadline) { "the new address did not arrive" }
            Thread.sleep(50)
        }
        stop("n5")
        assertEquals(bytes("value"), answer(running.getValue("n4").get(bytes("last"))))
    }

    private fun replace(dead: String, new: String, host: String) {
        running.remove(dead)?.close()
        start(NodeOptions(new, mapOf(new to addresses.getValue(new)), directory.resolve(new), joinThrough = addresses.getValue(host)))

        val node = running.getValue(host)
        val result = node.removeNode(dead)
        awaitCondition { node.nodes.current[dead]?.state == NodeState.LEAVING }
        replaceRanges(node, dead, new)
        result.get(60, TimeUnit.SECONDS)
    }

    private fun replaceRanges(host: StoneforgeNode, old: String, new: String) {
        // Drive the range steps directly so this test isolates the removal from placement decisions.
        for (range in host.replicas.locations.all) {
            host.changes.start(range.range.id, Replacement(old, new)).get(30, TimeUnit.SECONDS)
        }
    }

    private fun awaitCondition(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "the cluster did not converge" }
            Thread.sleep(20)
        }
    }

    private fun awaitFollower(hosts: Map<String, StoneforgeNode>): Map.Entry<String, StoneforgeNode> {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (System.nanoTime() < deadline) {
            for (entry in hosts.entries) {
                if (entry.value.replicas.all.any { it.leaderId in hosts && it.leaderId != entry.key }) return entry
            }
            Thread.sleep(20)
        }

        error("none of the surviving nodes follows a leader")
    }

    private fun start(options: NodeOptions): StoneforgeNode = StoneforgeNode.start(options).also { running[options.nodeId] = it }

    private fun stop(id: String) = assertNotNull(running.remove(id)).close()

    private fun bytes(text: String) = Bytes.ofUtf8(text)

    private fun <T> answer(future: CompletableFuture<T>): T = future.get(10, TimeUnit.SECONDS)
}
