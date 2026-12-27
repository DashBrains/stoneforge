package com.dashbrains.stoneforge

import com.dashbrains.stoneforge.network.localAddresses
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ReplaceNodeTest {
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
        stop("n3")

        val newAddress = addresses.getValue("n4")
        val newNode = start(NodeOptions("n4", mapOf("n4" to newAddress), directory.resolve("n4"), joinThrough = addresses.getValue("n1")))
        val hosts = running.filterKeys { it != "n4" }
        val (hostId, host) = awaitFollower(hosts)
        val progress = ConcurrentLinkedQueue<String>()
        host.replaceNode("n3", "n4", newAddress) { progress += it }.get(60, TimeUnit.SECONDS)

        for (rangeId in 1..3) assertTrue("range $rangeId: replacement is done" in progress, "$progress")
        for (key in keys) assertEquals(value, answer(newNode.get(key)))

        val other = hosts.keys.single { it != hostId }
        running.getValue(other).replaceNode("n3", "n4", newAddress).get(30, TimeUnit.SECONDS)
        stop(other)

        val newValue = bytes("value after replacement")
        for (key in keys) {
            assertEquals(WriteResult.Applied, answer(host.put(key, newValue)))
            assertEquals(newValue, answer(newNode.get(key)))
        }
    }

    @Test
    fun `a call waits for a node that does not run yet or runs somewhere else`() {
        val founders = addresses.filterKeys { it in setOf("n1", "n2", "n3") }
        for (id in listOf("n1", "n2")) start(NodeOptions(id, founders, directory.resolve(id)))
        val host = running.getValue("n1")
        val progress = LinkedBlockingQueue<String>()
        val replacement = host.replaceNode("n3", "n4", addresses.getValue("n4")) { progress += it }
        assertContains(checkNotNull(progress.poll(20, TimeUnit.SECONDS)), "n4 does not answer")

        // It would find itself among the members and refuse to start if the call had already added it.
        start(NodeOptions("n4", mapOf("n4" to addresses.getValue("n4")), directory.resolve("n4"), joinThrough = addresses.getValue("n1")))
        replacement.get(60, TimeUnit.SECONDS)

        val wrong = host.replaceNode("n3", "n5", addresses.getValue("n4")) { progress += it }
        val problem = generateSequence { progress.poll(20, TimeUnit.SECONDS) }.first { "range" !in it }
        assertContains(problem, "is not n5")
        wrong.cancel(false)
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

        replace("n3", "n4", host = "n2")

        stop("n1")
        start(NodeOptions("n1", founders, directory.resolve("wiped"))).stopped.get(30, TimeUnit.SECONDS)
        stop("n1")
        start(NodeOptions("n1", founders, directory.resolve("n1")))
        assertEquals(bytes("value"), answer(running.getValue("n1").get(bytes("key 1"))))

        replace("n2", "n5", host = "n1")

        // Of the nodes it knows, only n1 is left to refuse it.
        start(NodeOptions("n3", founders, directory.resolve("n3"))).stopped.get(30, TimeUnit.SECONDS)
        stop("n3")

        replace("n1", "n6", host = "n4")

        stop("n5")
        val newest = running.getValue("n6")
        assertEquals(WriteResult.Applied, answer(newest.put(bytes("last"), bytes("value"))))
        for (key in listOf("key 0", "key 2999", "last")) assertEquals(bytes("value"), answer(newest.get(bytes(key))))
        assertEquals(setOf("n4", "n5", "n6"), newest.replicas.members().keys)

        // A node that joined needs neither the address it joined through nor the members in its settings.
        stop("n4")
        start(NodeOptions("n4", mapOf("n4" to addresses.getValue("n4")), directory.resolve("n4")))
        assertEquals(bytes("value"), answer(running.getValue("n4").get(bytes("last"))))
    }

    private fun replace(dead: String, new: String, host: String) {
        running.remove(dead)?.close()
        val address = addresses.getValue(new)
        start(NodeOptions(new, mapOf(new to address), directory.resolve(new), joinThrough = addresses.getValue(host)))

        running.getValue(host).replaceNode(dead, new, address).get(60, TimeUnit.SECONDS)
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
