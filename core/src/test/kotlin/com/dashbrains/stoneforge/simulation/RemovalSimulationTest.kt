package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.raft.Move
import com.dashbrains.stoneforge.raft.Replacement
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeState
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class RemovalSimulationTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `a dead node is removed after the caller that leads the cluster range loses power`() = remove(isDead = true)

    @Test
    fun `a healthy node is removed after the caller that holds the cluster range loses power`() = remove(isDead = false)

    private fun remove(isDead: Boolean) = SimulatedCluster(
        seed = 81, directory, nodeCount = 5, copies = 3, splitKeys = listOf(bytes("m")),
    ).use { cluster ->
        cluster.awaitRegistration()
        val clusterLeader = cluster.awaitLeader(KeyRange.CLUSTER)
        val follower = cluster.runningNodes.first { it != clusterLeader && it.replicas.cluster != null }
        val (caller, old) = if (isDead) clusterLeader to follower else follower to clusterLeader
        val ranges = listOf(KeyRange.CLUSTER) + cluster.ranges
        val sourceRanges = ranges.filter { range -> old.id in cluster.awaitLeader(range).replicas[range.id].committedMembers.nodeIds }
        assertTrue(KeyRange.CLUSTER in sourceRanges)
        assertTrue(sourceRanges.any { !it.isCluster })

        val target = if (isDead) "n6" else "n5"
        val keys = listOf(bytes("a"), bytes("z"))
        keys.forEach(cluster::store)
        if (isDead) {
            cluster.join(target)
            cluster.crash(old.id)
        }
        val result = caller.membership.removal.start(old.id) {}
        assertTrue(cluster.loop.runUntil(15_000) { caller.membership.nodes[old.id]?.state == NodeState.LEAVING })

        val acknowledged = mutableSetOf<Bytes>()
        var writes = 0
        var keepWriting = true
        fun writeNext(): Unit = cluster.loop.after(250) {
            if (!keepWriting) return@after

            val nodes = cluster.runningNodes.filter { it.isRunning }
            val node = nodes[cluster.random.nextInt(nodes.size)]
            val prefix = if (writes % 2 == 0) "a" else "z"
            val key = bytes("$prefix${writes++}")
            node.store.put(key, key).whenComplete { answer, _ ->
                if (answer == WriteResult.Applied) acknowledged += key
            }
            writeNext()
        }
        writeNext()

        cluster.crash(caller.id)
        assertIs<StoreException.Unavailable>(result.handle { _, failure -> failure }.join())
        cluster.loop.after(5_000) { cluster.start(caller.id) }

        // Keep the placement fixed so the test exercises the removal and handover independently.
        val host = cluster.runningNodes.first { it.id !in setOf(old.id, target) && it.replicas.cluster == null }
        for (range in sourceRanges) {
            val plan = if (isDead) Replacement(old.id, target) else Move(old.id, target)
            val change = host.changes.start(range.id, plan)
            assertTrue(cluster.loop.runUntil(60_000, change::isDone), "range ${range.label} did not move")
            change.join()
        }

        val witness = host.membership
        assertTrue(cluster.loop.runUntil(20_000) { witness.nodes[old.id]?.isRemoved == true })
        if (isDead) cluster.start(old.id)
        val removed = cluster.runningNode(old.id)
        assertTrue(cluster.loop.runUntil(10_000, removed.replicas.stopped::isDone), "the removed node still runs")
        assertFalse(removed.isRunning)
        cluster.retire(old.id)

        // A new split inherits the already drained membership.
        cluster.awaitCall { it.store.split(bytes("t")) }
        keepWriting = false
        cluster.loop.runFor(10_000)
        assertTrue(writes > 10 && acknowledged.size > 10, "only ${acknowledged.size} of $writes writes succeeded")
        cluster.requireFullCopies(keys + acknowledged)
        for ((range, replicas) in cluster.finalReplicas()) {
            assertTrue(replicas.all { old.id !in it.committed.nodeIds && old.id !in it.effective.nodeIds }, "range ${range.label} still names ${old.id}")
        }
        assertEquals(NodeState.REMOVED, witness.nodes[old.id]?.state)
    }

    private fun bytes(text: String) = Bytes.ofUtf8(text)
}
