package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.history.LinearizabilityChecker
import com.dashbrains.stoneforge.raft.MembersStep
import com.dashbrains.stoneforge.raft.Move
import com.dashbrains.stoneforge.raft.Replacement
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.KeyRange
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Three of five nodes keep each range. The node that a range leaves is up, and it has to delete its copy. */
class MovedRangeTest {

    @TempDir
    lateinit var directory: Path

    private enum class Origin { LEADER, FOLLOWER }

    /** The clients call every node all the time, the one that gives the range up included. */
    @Test
    fun `a range moves away from a node and comes back while clients use it`() {
        val cases = Origin.entries.flatMap { origin -> listOf(0.0, 0.02).flatMap { faultRate -> (1L..2).map { Triple(origin, faultRate, it) } } }

        cases.parallelStream().forEach { (origin, faultRate, seed) ->
            try {
                withCluster(seed) { cluster -> moveThereAndBack(cluster, origin, faultRate) }
            } catch (failure: Throwable) {
                throw AssertionError("the $origin gives the range up, fault rate $faultRate, seed $seed: ${failure.message}", failure)
            }
        }
    }

    private fun moveThereAndBack(cluster: SimulatedCluster, origin: Origin, faultRate: Double) {
        val range = cluster.ranges.single()
        cluster.awaitRegistration()
        val clients = SimulatedClients(cluster, clientCount = 6)
        cluster.messageFaultRate = faultRate
        val old = nodeWith(cluster, origin)

        cluster.move(range.id, old, "n4")
        cluster.awaitDeletion(old, range)
        cluster.loop.runFor(5_000)
        val number = numberOf(cluster, "n4", range)
        assertTrue(number > 0)

        cluster.move(range.id, "n4", old)
        cluster.awaitDeletion("n4", range, number)
        assertTrue(numberOf(cluster, old, range) > number, "the node came back with an old number")
        assertTrue(cluster.loop.runUntil(10_000) { cluster.runningNode(old).servesItself(bytes("a")) }, "$old does not serve the range again")

        cluster.messageFaultRate = 0.0
        cluster.loop.runFor(15_000)
        clients.isClusterHealthy = true
        cluster.loop.runFor(10_000)
        clients.stop()
        cluster.loop.runFor(10_000)
        clients.readEverything()
        assertTrue(clients.history.size > 100, "only ${clients.history.size} calls")
        assertTrue(clients.remoteWeakReadCountWhileHealthy > 0)
        assertTrue(LinearizabilityChecker(emptyList()).isLinearizable(clients.history), clients.history.joinToString("\n"))
        cluster.requireFullCopies(emptyList())
    }

    @Test
    fun `a removed node that hears of nobody keeps its data until it does`() = withCluster { cluster ->
        val range = cluster.ranges.single()
        cluster.store(bytes("a"))
        cluster.awaitRegistration()
        val old = nodeWith(cluster, Origin.FOLLOWER)
        val before = contentsOf(cluster.runningNode(old))
        cluster.isolate(setOf(old))
        cluster.move(range.id, old, "n4")

        cluster.loop.runFor(30_000)
        assertEquals(before, contentsOf(cluster.runningNode(old)))
        // After a restart, it does not even remember who else keeps the range.
        cluster.crash(old)
        cluster.start(old)
        cluster.loop.runFor(30_000)
        assertEquals(before, contentsOf(cluster.runningNode(old)))
        assertTrue(cluster.keeps(old, range.id))

        cluster.heal()
        cluster.awaitDeletion(old, range)
        cluster.requireFullCopies(listOf(bytes("a")))
    }

    @Test
    fun `a node whose power fails while it deletes a range ends up without it`() = interruptDeletion { _, _ -> }

    /** Whoever stops a node closes the database afterwards, so nothing may touch that anymore. */
    @Test
    fun `a node that stops while it deletes a range leaves the disk alone afterwards`() = interruptDeletion { cluster, old ->
        val node = cluster.runningNode(old)
        val stopped = node.replicas.stop()
        assertTrue(cluster.loop.runUntil(10_000, stopped::isDone), "$old does not stop")

        val left = node.database.rocks.latestSequenceNumber
        cluster.loop.runFor(10_000)
        assertEquals(left, node.database.rocks.latestSequenceNumber, "$old wrote to its disk after it had stopped")
    }

    /** Runs [interrupt] and cuts the power a few events later each time, from the moment when the node stops serving the range. */
    private fun interruptDeletion(interrupt: (cluster: SimulatedCluster, old: String) -> Unit) {
        val wasDeleted = (0..60 step 3).toList().parallelStream().map { eventCount ->
            var wasDeleted = false
            withCluster { cluster -> wasDeleted = interruptDeletion(cluster, eventCount, interrupt) }

            wasDeleted
        }.toList()

        assertEquals(setOf(false, true), wasDeleted.toSet(), "every interruption fell on the same side of the deletion: $wasDeleted")
    }

    /** Returns whether the replica was gone before the interruption. */
    private fun interruptDeletion(cluster: SimulatedCluster, eventCount: Int, interrupt: (SimulatedCluster, String) -> Unit): Boolean {
        val range = cluster.ranges.single()
        val key = bytes("a")
        cluster.store(key)
        cluster.awaitRegistration()
        val old = nodeWith(cluster, Origin.FOLLOWER)
        cluster.advanceUntil(range.id, Move(old, "n4")) { it == MembersStep.Remove(old) }
        assertTrue(cluster.loop.runUntil(10_000) { !cluster.runningNode(old).servesItself(key) })

        var passed = 0
        cluster.loop.runUntil(10_000) { passed++ >= eventCount }
        val wasDeleted = !cluster.keeps(old, range.id)
        interrupt(cluster, old)
        cluster.crash(old)
        cluster.loop.runFor(300)
        cluster.start(old)

        cluster.awaitDeletion(old, range)
        cluster.move(range.id, old, "n4")
        cluster.requireFullCopies(listOf(key))

        return wasDeleted
    }

    @Test
    fun `a member that was removed before it had any data deletes its empty replica`() = withCluster { cluster ->
        val range = cluster.ranges.single()
        cluster.store(bytes("a"))
        cluster.awaitRegistration()
        cluster.network.dropMessage = { _, to, _, message -> to == "n4" && message is ReplicaMessage.Data }
        assertEquals(MembersStep.AddLearner("n4"), cluster.moveStep(range.id, "n1", "n4"))
        assertTrue(cluster.loop.runUntil(10_000) { cluster.keeps("n4", range.id) })
        val number = numberOf(cluster, "n4", range)

        assertIs<MembersStep.Refused>(cluster.moveStep(range.id, "n1", "n5"))
        // A replacement removes a learner that something else has left behind.
        val dropped = cluster.awaitCall { it.replicas.advance(range.id, Replacement("n1", "n5")) }
        assertEquals(MembersStep.Remove("n4"), dropped)
        cluster.awaitDeletion("n4", range, number)
        cluster.move(range.id, "n1", "n5")
        cluster.awaitDeletion("n1", range)
        cluster.requireFullCopies(listOf(bytes("a")))
    }

    @Test
    fun `the list of nodes moves to another node and every node still reads and changes it`() = withCluster { cluster ->
        cluster.awaitRegistration()
        for ((from, to) in listOf("n1" to "n4", "n2" to "n5")) {
            cluster.move(KeyRange.CLUSTER.id, from, to)
            cluster.awaitDeletion(from, KeyRange.CLUSTER)
            assertNull(cluster.runningNode(from).replicas.cluster)
        }

        for ((index, node) in cluster.runningNodes.withIndex()) {
            val new = ClusterNode("other$index", cluster.addressOf("other$index"), instanceId = index + 10L)
            cluster.await(node.membership.registry.join(new))
            for (reader in cluster.runningNodes) assertEquals(new, cluster.await(reader.replicas.readNodes())[new.id])
        }
    }

    @Test
    fun `calls that begin while a node gives a range up are answered by the others`() = withCluster { cluster ->
        val range = cluster.ranges.single()
        val key = bytes("a")
        cluster.store(key)
        cluster.awaitRegistration()
        val old = nodeWith(cluster, Origin.LEADER)
        val node = cluster.runningNode(old)
        val writes = mutableListOf<CompletableFuture<WriteResult>>()
        val reads = mutableListOf<CompletableFuture<Bytes?>>()
        var isMoving = true
        fun callOften() {
            writes += node.store.put(key, bytes("value"))
            reads += Consistency.entries.map { node.store.get(key, it) }
            if (isMoving) cluster.loop.after(5, ::callOften)
        }
        // So many writes would keep the new node behind, so they begin once it votes. The old one still leads then.
        cluster.advanceUntil(range.id, Move(old, "n4")) { it == MembersStep.Promote("n4") }
        callOften()
        cluster.move(range.id, old, "n4")

        cluster.awaitDeletion(old, range)
        isMoving = false
        cluster.loop.runFor(10_000)
        assertTrue(writes.size > 50)
        assertEquals(setOf(WriteResult.Applied), writes.map { it.join() }.toSet<Any>())
        assertEquals(setOf(bytes("value")), reads.map { it.join() }.toSet<Any?>())
    }

    private fun nodeWith(cluster: SimulatedCluster, origin: Origin): String {
        val leader = cluster.awaitLeader().id
        if (origin == Origin.LEADER) return leader

        return cluster.runningNodes.first { it.id != leader && it.replicas.ranges.isNotEmpty() }.id
    }

    private fun numberOf(cluster: SimulatedCluster, id: String, range: KeyRange): Long = cluster.runningNode(id).replicas[range.id].id.number

    private fun withCluster(seed: Long = 1, test: (SimulatedCluster) -> Unit) =
        SimulatedCluster(seed, Files.createTempDirectory(directory, "cluster"), nodeCount = 5, copies = 3).use(test)

    private fun bytes(value: String) = Bytes.ofUtf8(value)
}
