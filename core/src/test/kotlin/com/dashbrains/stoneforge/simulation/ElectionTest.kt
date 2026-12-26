package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.raft.NodeId
import com.dashbrains.stoneforge.raft.RocksRaftStore
import com.dashbrains.stoneforge.raft.put
import com.dashbrains.stoneforge.storage.NodeDatabase
import io.microraft.model.impl.DefaultRaftModelFactory
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

/** Elections that need more than a majority of running nodes. */
class ElectionTest {

    @TempDir
    lateinit var directory: Path

    private val key = Bytes.ofUtf8("key")

    /**
     * Only the node with the longer log can win, but the other one has seen a later term. That
     * happens when nodes go down in the middle of elections.
     */
    @Test
    fun `two nodes elect a leader when the one with the shorter log is in a later term`() {
        SimulatedCluster(seed = 1, directory).use { cluster ->
            cluster.await(cluster.awaitLeader().replica.put(key, Bytes.ofUtf8("old")))
            val leader = cluster.awaitLeader()
            val behind = cluster.runningNodes.first { it != leader }.id
            cluster.isolate(setOf(behind))
            cluster.await(leader.replica.put(key, Bytes.ofUtf8("new")))

            cluster.nodeIds.forEach(cluster::crash)
            raiseTerm(cluster, behind)
            cluster.heal()
            listOf(behind, leader.id).forEach(cluster::start)

            val read = checkNotNull(cluster.node(behind)).replica.get(key)
            assertEquals(Bytes.ofUtf8("new"), cluster.await(read))
            assertEquals(WriteResult.Applied, cluster.await(cluster.awaitLeader().replica.put(key, Bytes.EMPTY)))
        }
    }

    private fun raiseTerm(cluster: SimulatedCluster, id: String) = NodeDatabase.open(directory.resolve("$id-1")).use { database ->
        val state = DefaultRaftModelFactory().createRaftTermPersistentStateBuilder().setTerm(50).setVotedFor(NodeId(id)).build()

        RocksRaftStore(database, cluster.ranges.single(), id, cluster.nodeIds.toSet()).persistAndFlushTerm(state)
    }
}
