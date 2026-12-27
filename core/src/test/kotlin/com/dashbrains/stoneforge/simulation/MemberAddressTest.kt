package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.raft.ReplacementStep
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Every node has to learn where a new node is, on whichever way the news reaches it, and has to know it after a restart. */
class MemberAddressTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `the address comes with the log`() = withCluster { cluster ->
        val old = cluster.awaitLeader().id
        cluster.store(bytes("a"))
        cluster.join("n4")
        val new = checkNotNull(cluster.node("n4")).replicas
        assertEquals(emptySet(), new.members().keys, "it takes those that created the cluster for its members")
        assertFalse(new.joinedMembers().areComplete)
        cluster.addLearner(old)

        cluster.loop.runFor(2_000)
        assertTrue(new.joinedMembers().areComplete)
        cluster.requireAddress(nodeCount = 4)
        for (node in cluster.runningNodes) {
            assertEquals(cluster.nodeIds.toSet(), node.replicas.members().keys)
            assertEquals(cluster.founders.toSet(), node.replicas.voters(), "a learner counts as a voter")
        }
        cluster.restartAll()
        cluster.requireAddress(nodeCount = 4)

        cluster.finish(cluster.replace(old, "n4"))
        cluster.lose(old)
        cluster.loop.runFor(2_000)
        cluster.requireAddress(nodeCount = 3)
        for (node in cluster.runningNodes) {
            assertEquals(cluster.nodeIds.toSet(), node.replicas.members().keys, "the replaced node is still a member")
            assertEquals(cluster.nodeIds.toSet(), node.replicas.voters())
        }
    }

    @Test
    fun `the address stays after the log no longer holds the change`() = withCluster { cluster ->
        val dead = cluster.loseLeader()
        cluster.join("n4")
        cluster.finish(cluster.replace(dead, "n4"))
        repeat(50) { cluster.store(bytes("a")) }

        cluster.restartAll()
        cluster.requireAddress(nodeCount = 3)
    }

    /** The node gets the members with the snapshot, and has never seen the change itself. */
    @Test
    fun `the address comes with a snapshot`() = withCluster { cluster ->
        val old = cluster.awaitLeader().id
        val absent = cluster.nodeIds.first { it != old }
        cluster.isolate(setOf(absent))
        cluster.join("n4")
        cluster.addLearner(old)
        repeat(50) { cluster.await(checkNotNull(cluster.lastLeader).store.put(bytes("a"), bytes("value"))) }
        assertTrue("n4" !in checkNotNull(cluster.node(absent)).replicas.members())
        val transferCount = cluster.dataTransferCount

        cluster.heal()
        cluster.loop.runFor(10_000)
        assertTrue(cluster.dataTransferCount > transferCount, "the absent node caught up from the log")
        cluster.requireAddress(nodeCount = 4)
        cluster.restartAll()
        cluster.requireAddress(nodeCount = 4)
    }

    /** No entry in the log of the new range says who its first members are. */
    @Test
    fun `the address comes with a split, also for a node that missed it`() = withCluster { cluster ->
        val dead = cluster.loseLeader()
        cluster.join("n4")
        cluster.finish(cluster.replace(dead, "n4"))
        val absent = cluster.runningNodes.first { it.id != "n4" && it != cluster.awaitLeader() }.id
        cluster.crash(absent)
        cluster.awaitCall { it.store.split(bytes("m")) }
        repeat(30) { cluster.store(bytes("a")) }

        cluster.start(absent)
        cluster.loop.runFor(10_000)
        assertTrue(cluster.missedSplitTransferCount > 0, "the absent node saw the split in the log")
        cluster.requireAddress(nodeCount = 3, rangeCount = 2)
        cluster.restartAll()
        cluster.requireAddress(nodeCount = 3, rangeCount = 2)
    }

    /** Takes only the first step, so that [old] still votes. */
    private fun SimulatedCluster.addLearner(old: String) {
        val replacement = SimulatedReplacement(this, old, "n4")
        replacement.afterStep = { _, _ -> replacement.isPaused = true }
        replacement.start()

        assertTrue(loop.runUntil(20_000) { replacement.steps.isNotEmpty() }, "nobody added the new node")
        assertEquals<List<Any>>(listOf(ReplacementStep.AddLearner("n4", addressOf("n4"))), replacement.steps.map { it.second })
    }

    private fun SimulatedCluster.restartAll() {
        nodeIds.forEach(::crash)
        nodeIds.forEach(::start)
        for (node in runningNodes) await(node.started)
    }

    /** Checks each range by itself, because the members of the whole node hide a range that does not know the address. */
    private fun SimulatedCluster.requireAddress(nodeCount: Int, rangeCount: Int = 1) {
        assertEquals(nodeCount, runningNodes.size)

        for (node in runningNodes) {
            assertEquals(rangeCount, node.replicas.all.size)
            assertEquals(addressOf("n4"), node.replicas.members()["n4"], "on ${node.id}")
            for (replica in node.replicas.all) assertEquals(addressOf("n4"), replica.effectiveMembers.addresses["n4"], "in ${replica.range.label} on ${node.id}")
        }
    }

    private fun withCluster(test: (SimulatedCluster) -> Unit) = SimulatedCluster(seed = 1, Files.createTempDirectory(directory, "cluster")).use(test)

    private fun bytes(text: String) = Bytes.ofUtf8(text)
}
