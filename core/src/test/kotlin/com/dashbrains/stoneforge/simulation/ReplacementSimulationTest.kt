package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.raft.Replacement
import com.dashbrains.stoneforge.raft.ReplacementStep
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.range.NodeReplacement
import com.dashbrains.stoneforge.storage.KeyRange
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Replaces nodes at chosen moments. The three nodes start with one range. */
class ReplacementSimulationTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `a new node takes over from a dead one, and then any other node can fail`() = withCluster { cluster ->
        val keys = cluster.splitAndFill()
        val dead = cluster.loseLeader()
        cluster.join("n4")
        for (consistency in listOf(Consistency.EVENTUAL, Consistency.BEST_EFFORT)) {
            val read = checkNotNull(cluster.node("n4")).store.get(keys.first(), consistency)
            cluster.loop.runFor(2_000)
            assertTrue(read.isCompletedExceptionally, "the empty node answered a $consistency read")
        }

        val replacement = cluster.replace(dead, "n4")
        cluster.finish(replacement)

        val expected = listOf(ReplacementStep.AddLearner("n4"), ReplacementStep.Remove(dead), ReplacementStep.Promote("n4"))
        for (range in cluster.runningNodes.first().replicas.ranges + KeyRange.CLUSTER) assertEquals(expected, replacement.stepsIn(range.id), range.label)
        assertEquals(3, cluster.dataTransfers.size, "not every range came by itself: ${cluster.dataTransfers}")
        cluster.requireFullCopies(keys)
        for (id in cluster.nodeIds) {
            cluster.crash(id)
            for (key in keys) assertTrue(cluster.awaitCall { it.store.get(key) } != null)
            cluster.start(id)
            cluster.loop.runFor(3_000)
        }
    }

    @Test
    fun `the replacement call finishes across power loss lost messages and a concurrent split`() {
        SimulatedCluster(seed = 71001, directory, nodeCount = 5).use { cluster ->
            val keys = cluster.splitAndFill()
            val dead = cluster.loseLeader()
            val new = "n6"
            cluster.join(new)
            val leader = cluster.awaitLeader()
            val host = cluster.runningNodes.first { it != leader && it.id != new }
            assertTrue(cluster.loop.runUntil(5_000) { host.replica.leaderId == leader.id })

            var dropped = 0
            cluster.extraDelayMillis = { from, to ->
                if (from == new || to == new) {
                    dropped++
                    null
                } else {
                    0
                }
            }
            val progress = mutableListOf<String>()
            NodeReplacement(
                nodeId = host.id,
                founders = cluster.founders.toSet(),
                nodes = { host.membership.nodes },
                ranges = { listOf(host.replicas.cluster) + host.replicas.all },
                problemWith = { CompletableFuture.completedFuture(null) },
                remove = host.membership.registry::remove,
                isStopping = { host.replicas.isStopping },
                executor = host.executor,
                clock = cluster.loop.clock,
            ).use { driver ->
                val result = driver.start(dead, new) { progress += it }
                assertTrue(cluster.loop.runUntil(20_000) { "range 0: added $new as a learner" in progress }, "$progress")

                val crashed = cluster.runningNodes.first { it != host && it != leader && it.id != new }.id
                cluster.crash(crashed)
                cluster.awaitCall { it.store.split(bytes("c")) }
                assertFalse(result.isDone)
                assertTrue(dropped > 0, "the network dropped no messages")
                cluster.start(crashed)
                cluster.extraDelayMillis = { _, _ -> 0 }
                cluster.messageFaultRate = 0.05

                assertTrue(cluster.loop.runUntil(120_000, result::isDone), "$progress")
                result.join()
            }

            cluster.messageFaultRate = 0.0
            cluster.requireFullCopies(keys)
            assertEquals(4, host.replicas.ranges.size)
            cluster.crash(leader.id)
            for (key in keys) assertEquals(bytes("value"), cluster.awaitCall { it.store.get(key) })
        }
    }

    @Test
    fun `a delayed request cannot remove a learner added by a later replacement`() = withCluster { cluster ->
        val dead = cluster.loseLeader()
        val leader = cluster.awaitLeader()
        val sender = cluster.runningNodes.single { it != leader }
        val earlier = Replacement(dead, "n4")
        val later = Replacement(dead, "n5")
        val delayed = ReplicaMessage.ReplacementRequest(1, earlier, membersIndex = 0)

        assertIs<ReplacementStep.AddLearner>(cluster.await(leader.replica.advance(later)))
        leader.replica.receive(sender.id, delayed)

        assertFalse(cluster.loop.runUntil(2_000) { later.new !in leader.replica.effectiveMembers.all })
    }

    /** Shows what the list and the known peers protect from. One disk is lost for good, and one node restarts once. */
    @Test
    fun `an empty node with the old ID loses an acknowledged write if nobody refuses it`() = withCluster { cluster ->
        cluster.admitsEveryone = true
        bringBackEmpty(cluster)

        // The two nodes elect one of them, although neither has the write. Its place in the log gets another entry.
        val failure = assertFailsWith<AssertionError> { cluster.loop.runFor(10_000) }
        assertTrue(failure.message.orEmpty().contains("another node held"), "failed for another reason: $failure")
    }

    /** The one node that is left is no majority, so the cluster waits for the leader and its data. */
    @Test
    fun `an empty node with the old ID stops as soon as another node shows it the list`() = withCluster { cluster ->
        cluster.awaitRegistration()
        val (leader, lost) = bringBackEmpty(cluster)
        cluster.loop.runFor(5_000)
        assertTrue(checkNotNull(cluster.node(lost)).replicas.stopped.isDone, "the empty node goes on")

        cluster.start(leader)
        assertEquals(bytes("value"), cluster.awaitCall { it.store.get(bytes("a")) })
    }

    /** No list says which instance is the right one yet. Only the node that met the first one knows. */
    @Test
    fun `an empty node with the old ID gets nowhere before anyone is registered`() = withCluster { cluster ->
        cluster.isRegistrationPaused = true
        val (leader, lost) = bringBackEmpty(cluster)
        cluster.loop.runFor(10_000)
        val empty = checkNotNull(cluster.node(lost))
        assertTrue(empty.isRunning, "nothing proves that it has lost its data")

        cluster.start(leader)
        assertEquals(bytes("value"), cluster.awaitCall { it.store.get(bytes("a")) })
        cluster.isRegistrationPaused = false
        cluster.loop.runFor(10_000)
        assertEquals(setOf(leader), cluster.runningNodes.map { it.id }.toSet() intersect setOf(leader, lost))
        for (node in cluster.runningNodes) assertEquals(cluster.nodeIds.toSet(), node.membership.nodes.activeIds, "the empty node registered")

        cluster.join("n4")
        cluster.finish(cluster.replace(lost, "n4"))
        cluster.loop.runFor(5_000)
        assertTrue(empty.replicas.stopped.isDone, "the empty node goes on after its removal")
        cluster.requireFullCopies(listOf(bytes("a")))
    }

    /** Returns the leader that is down and the node that came back without its data. The write of `a` was acknowledged before. */
    private fun bringBackEmpty(cluster: SimulatedCluster): Pair<String, String> {
        val leader = cluster.awaitLeader().id
        val (lost, behind) = cluster.nodeIds - leader
        cluster.isolate(setOf(behind))
        cluster.store(bytes("a"))

        cluster.lose(lost)
        cluster.crash(leader)
        // What the leader sent to the isolated node gets lost.
        cluster.loop.runFor(100)
        cluster.startOutside(lost)
        cluster.heal()

        return leader to lost
    }

    @Test
    fun `a split at any moment of the replacement leaves no range with the dead node`() = (-1..2).toList().parallelStream().forEach { stepNumber ->
        withCluster { cluster ->
            val keys = cluster.splitAndFill()
            val dead = cluster.loseLeader()
            cluster.join("n4")
            val first = cluster.ranges.single().id
            val replacement = SimulatedReplacement(cluster, dead, "n4")
            val split = { cluster.runningNodes.first { it.id != "n4" }.store.split(bytes("c")) }
            var result: CompletableFuture<Unit>? = null
            replacement.afterStep = { rangeId, _ -> if (rangeId == first && replacement.stepsIn(first).size == stepNumber + 1) result = split() }
            if (stepNumber < 0) result = split()
            replacement.start()

            cluster.finish(replacement)
            cluster.await(checkNotNull(result))
            cluster.loop.runFor(3_000)
            assertTrue(cluster.runningNodes.all { it.replicas.ranges.size == 4 })
            cluster.requireFullCopies(keys)
        }
    }

    /** The members of a new range are those of the one it was cut from. One node misses the split and gets the range with the data. */
    @Test
    fun `a split after the replacement gives the range to the new node`() = withCluster { cluster ->
        val keys = cluster.splitAndFill()
        val dead = cluster.loseLeader()
        cluster.join("n4")
        cluster.finish(cluster.replace(dead, "n4"))
        cluster.requireFullCopies(keys)

        val absent = cluster.runningNodes.first { it.id != "n4" && it != cluster.awaitLeader() }.id
        cluster.crash(absent)
        cluster.awaitCall { it.store.split(bytes("ab")) }
        repeat(30) { cluster.store(bytes("a")) }
        cluster.start(absent)
        cluster.loop.runFor(5_000)

        assertTrue(cluster.missedSplitTransferCount > 0, "the absent node saw the split in the log")
        cluster.requireFullCopies(keys)
    }

    /** Also while it leads all ranges. It hands them over first, so that its own log never says that it was removed. */
    @Test
    fun `a node that still runs can be replaced as well`() = listOf(true, false).forEach { isLeader ->
        withCluster { cluster ->
            val keys = cluster.splitAndFill()
            val leader = cluster.awaitLeader().id
            val old = if (isLeader) leader else cluster.nodeIds.first { it != leader }
            cluster.join("n4")
            cluster.finish(cluster.replace(old, "n4"))

            val replicas = checkNotNull(cluster.node(old)).replicas
            assertTrue(replicas.all.all { old in it.effectiveMembers.voting }, "the old node has its own removal in its log")
            assertTrue(cluster.loop.runUntil(3_000, replicas.stopped::isDone), "the old node goes on")
            cluster.lose(old)
            cluster.requireFullCopies(keys)
        }
    }

    /** The operator names a node that works while another one is down. Without it, the range could not commit anything. */
    @Test
    fun `a wrong ID does not remove a node that the range needs`() = listOf(true, false).forEach { namesLeader ->
        withCluster { cluster ->
            val keys = cluster.splitAndFill()
            val dead = cluster.loseLeader()
            cluster.join("n4")
            val leader = cluster.awaitLeader().id
            val healthy = if (namesLeader) leader else cluster.nodeIds.single { it != leader && it != "n4" }
            val wrong = cluster.replace(healthy, "n4")
            cluster.loop.runFor(60_000)
            wrong.isPaused = true

            assertEquals<List<Any>>(listOf(ReplacementStep.AddLearner("n4")), wrong.steps.map { it.second })
            cluster.finish(cluster.replace(dead, "n4"))
            cluster.requireFullCopies(keys)
        }
    }

    @Test
    fun `the old node cannot disturb the others when it comes back`() = withCluster { cluster ->
        val keys = cluster.splitAndFill()
        val dead = cluster.runningNodes.first { it != cluster.awaitLeader() }.id
        cluster.crash(dead)
        cluster.join("n4")
        cluster.finish(cluster.replace(dead, "n4"))
        val leads = { cluster.runningNodes.first().replicas.ranges.map { cluster.lastLeadOf(it.id) } }
        val before = leads()

        cluster.start(dead)
        cluster.loop.runFor(60_000)

        assertEquals(before, leads(), "the old node caused an election")
        val old = checkNotNull(cluster.node(dead))
        assertTrue(old.replicas.stopped.isDone, "nobody told the old node that it was removed")
        assertTrue(old.store.get(keys.first(), Consistency.EVENTUAL).isCompletedExceptionally, "the old node serves outdated data")
    }

    @Test
    fun `a second new node takes over when the first one is lost before it is done`() = (0..5).toList().parallelStream().forEach { stepNumber ->
        withCluster { cluster ->
            val keys = cluster.splitAndFill()
            val dead = cluster.loseLeader()
            cluster.join("n4")
            val first = SimulatedReplacement(cluster, dead, "n4")
            var isLost = false
            first.afterStep = { _, _ ->
                if (first.steps.size == stepNumber + 1) {
                    first.isPaused = true
                    cluster.lose("n4")
                    isLost = true
                }
            }
            first.start()
            assertTrue(cluster.loop.runUntil(60_000) { isLost })

            cluster.store(bytes("a"))
            cluster.join("n5")
            // The ranges that were done hold n4, and the others still hold the node that died first.
            for (old in listOf("n4", dead)) {
                val again = cluster.replace(old, "n5")
                cluster.loop.runFor(30_000)
                again.isPaused = true
                // The real replacement does this as well when it finds ranges that neither of its two nodes keeps.
                cluster.awaitCall { it.membership.registry.remove(old) }
            }
            cluster.requireFullCopies(keys)
        }
    }

    private fun withCluster(test: (SimulatedCluster) -> Unit) = SimulatedCluster(seed = 1, Files.createTempDirectory(directory, "cluster")).use(test)

    private fun bytes(text: String) = Bytes.ofUtf8(text)
}
