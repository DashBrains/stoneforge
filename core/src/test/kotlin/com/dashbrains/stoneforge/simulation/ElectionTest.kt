package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.raft.ReplicaId
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.raft.RocksRaftStore
import com.dashbrains.stoneforge.raft.put
import com.dashbrains.stoneforge.storage.NodeDatabase
import io.microraft.model.impl.DefaultRaftModelFactory
import io.microraft.model.message.VoteRequest
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Elections that need more than a majority of running nodes, or more time than usual. */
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

    /** A vote takes about half the election timeout. Three candidates that start together get none from each other. */
    @Test
    fun `nodes with slow disks elect a leader`() {
        for (seed in 1L..10) {
            SimulatedCluster(seed, directory.resolve("$seed"), syncMillis = 250).use { cluster ->
                assertEquals(WriteResult.Applied, cluster.await(cluster.awaitLeader().replica.put(key, Bytes.EMPTY)))
            }
        }
    }

    @Test
    fun `a candidate waits twice as long after each round until it knows a leader`() {
        SimulatedCluster(seed = 1, directory).use { cluster ->
            repeat(2) {
                val leader = cluster.awaitLeader().id
                val rounds = recordLostRounds(cluster)
                cluster.crash(leader)
                cluster.loop.runFor(30_000)

                assertTrue(rounds.isNotEmpty(), "nobody asked for votes")
                for ((id, startByTerm) in rounds) {
                    val waits = startByTerm.values.zipWithNext { start, next -> next - start }
                    val shortest = listOf(500L, 1_000) + List(waits.size) { 2_000L }
                    assertTrue(waits.size > 4, "$id stopped after $waits")
                    assertTrue(waits.zip(shortest).all { (wait, least) -> wait in least..<2 * least }, "$id waited $waits")
                    // Candidates that start together would otherwise do so again and again.
                    val longWaits = waits.drop(2)
                    assertTrue(longWaits.max() - longWaits.min() > 500, "$id waited $waits")
                }

                cluster.network.dropMessage = { _, _, _, _ -> false }
                cluster.start(leader)
                cluster.await(cluster.awaitLeader().replica.put(key, Bytes.EMPTY))
                // Every node hears from the new leader.
                cluster.loop.runFor(5_000)
            }
        }
    }

    /** Drops all requests for votes of the only range. Returns by sender when each of its rounds started, by term. */
    private fun recordLostRounds(cluster: SimulatedCluster): Map<String, Map<Int, Long>> {
        val rounds = mutableMapOf<String, MutableMap<Int, Long>>()
        cluster.network.dropMessage = { sender, _, rangeId, message ->
            val request = (message as? ReplicaMessage.Raft)?.message as? VoteRequest
            val isLost = request != null && rangeId == cluster.ranges.single().id
            if (isLost) rounds.getOrPut(sender, ::mutableMapOf).putIfAbsent(request.term, cluster.loop.nowMillis)
            isLost
        }

        return rounds
    }

    private fun raiseTerm(cluster: SimulatedCluster, id: String) = NodeDatabase.open(directory.resolve("$id-1")).use { database ->
        val state = DefaultRaftModelFactory().createRaftTermPersistentStateBuilder().setTerm(50).setVotedFor(ReplicaId(id, 0)).build()

        RocksRaftStore(database, cluster.ranges.single(), ReplicaId(id, 0), cluster.nodeIds.toSet()).persistAndFlushTerm(state)
    }
}
