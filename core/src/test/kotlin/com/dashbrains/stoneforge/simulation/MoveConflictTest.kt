package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.raft.MembersStep
import com.dashbrains.stoneforge.raft.Move
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A move of a range meets something else that changes the members or the leader of the same range. */
class MoveConflictTest {

    @TempDir
    lateinit var directory: Path

    private val key = Bytes.ofUtf8("key")

    @Test
    fun `a move and a replacement in one range both come to an end`() = forSeeds { seed ->
        withCluster(seed) { cluster ->
            val range = cluster.ranges.single()
            // The new nodes need some time for the data, so the two calls meet more than once.
            repeat(60) { cluster.store(Bytes.ofUtf8("key$it")) }
            val leader = cluster.awaitLeader()
            val (dead, from) = votersOf(cluster).filter { it != leader.id }
            val to = cluster.nodeIds.first { it !in votersOf(cluster) }
            cluster.lose(dead)
            cluster.join(NEW_NODE)
            val replacement = SimulatedReplacement(cluster, dead, NEW_NODE)
            replacement.start()
            val move = leader.changes.start(range.id, Move(from, to))

            assertTrue(cluster.loop.runUntil(60_000) { replacement.isDone && move.isDone }, "replaced: ${replacement.stepsIn(range.id)}, moved: ${move.isDone}")
            requireComplete(cluster, dead)
        }
    }

    @Test
    fun `replacing the source of an unfinished move leaves nothing behind`() = withCluster(seed = 1) { cluster ->
        val range = cluster.ranges.single()
        val from = votersOf(cluster).first { it != cluster.awaitLeader().id }
        val to = cluster.nodeIds.first { it !in votersOf(cluster) }
        cluster.advanceUntil(range.id, Move(from, to)) { it is MembersStep.Promote }
        cluster.lose(from)
        cluster.join(NEW_NODE)

        val replacement = SimulatedReplacement(cluster, from, NEW_NODE).apply { start() }

        assertTrue(cluster.loop.runUntil(60_000, replacement::isDone))
        assertEquals<List<MembersStep>>(listOf(MembersStep.Remove(from)), replacement.stepsIn(range.id))
        requireComplete(cluster, from)
        assertTrue(to in votersOf(cluster))
    }

    @Test
    fun `a move gives up once its destination was replaced`() = forSeeds { seed ->
        withCluster(seed) { cluster ->
            val range = cluster.ranges.single()
            val leader = cluster.awaitLeader()
            val from = votersOf(cluster).first { it != leader.id }
            val to = cluster.nodeIds.first { it !in votersOf(cluster) }
            val move = leader.changes.start(range.id, Move(from, to))
            assertTrue(cluster.loop.runUntil(10_000) { to in leader.replica.committedMembers.nodeIds })
            cluster.lose(to)
            cluster.join(NEW_NODE)

            val replacement = SimulatedReplacement(cluster, to, NEW_NODE).apply { start() }

            assertTrue(cluster.loop.runUntil(60_000) { replacement.isDone && move.isDone }, "replaced: ${replacement.isDone}, moved: ${move.isDone}")
            assertTrue(move.isCompletedExceptionally || to !in leader.membership.nodes.activeIds)
            cluster.loop.runFor(30_000)
            requireComplete(cluster, to)
        }
    }

    /** The leader that is about to leave gives its ranges to others, and has the fewest of them right after that. */
    @Test
    fun `the balancer does not hand a range back to the node that it leaves`() = forSeeds { seed ->
        val splitKeys = listOf("b", "c", "d", "e").map(Bytes::ofUtf8)
        withCluster(seed, splitKeys, balanceLeaders = true) { cluster ->
            cluster.loop.runFor(20_000)
            var movedLeaderCount = 0
            for (range in cluster.ranges) {
                val source = checkNotNull(cluster.lastLeaderOf(range))
                val voters = source.replicas[range.id].committedMembers.votingNodeIds
                // Nobody would hand a range to one that leads more than the others.
                val to = cluster.nodeIds.filter { it !in voters }.maxBy { id -> leadsOf(cluster, id) }
                if (leadsOf(cluster, to) < leadsOf(cluster, source.id)) continue

                val before = cluster.leadershipRequests.size
                cluster.await(cluster.runningNodes.first { it != source && it.id != to }.changes.start(range.id, Move(source.id, to)))
                val targets = cluster.leadershipRequests.drop(before).filter { it.rangeId == range.id }.map { it.target }
                assertFalse(source.id in targets, "range ${range.label} went back to ${source.id}: $targets")
                movedLeaderCount++
            }

            assertTrue(movedLeaderCount > 0, "seed $seed moves no leader")
        }
    }

    private fun leadsOf(cluster: SimulatedCluster, id: String): Int = cluster.ranges.count { cluster.lastLeadOf(it.id)?.first == id }

    private fun votersOf(cluster: SimulatedCluster): Set<String> = cluster.awaitLeader().replica.committedMembers.votingNodeIds

    private fun requireComplete(cluster: SimulatedCluster, gone: String) {
        val members = cluster.awaitLeader().replica.committedMembers

        assertEquals(3, members.votingNodeIds.size, "$members")
        assertEquals(members.votingNodeIds, members.nodeIds)
        assertFalse(gone in members.nodeIds)
        assertEquals(Bytes.ofUtf8("value"), cluster.await(cluster.runningNodes.first().store.get(key)))
    }

    private fun forSeeds(test: (Long) -> Unit) = (1L..4).toList().parallelStream().forEach(test)

    private fun withCluster(seed: Long, splitKeys: List<Bytes> = emptyList(), balanceLeaders: Boolean = false, test: (SimulatedCluster) -> Unit) =
        SimulatedCluster(seed, Files.createTempDirectory(directory, "cluster"), nodeCount = 5, splitKeys, balanceLeaders = balanceLeaders, copies = 3).use { cluster ->
            cluster.awaitRegistration()
            if (splitKeys.isEmpty()) cluster.await(cluster.awaitLeader().store.put(key, Bytes.ofUtf8("value")))
            test(cluster)
        }
}
