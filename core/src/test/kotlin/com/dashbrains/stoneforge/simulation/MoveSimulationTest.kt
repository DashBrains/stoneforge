package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.raft.MembersStep
import com.dashbrains.stoneforge.raft.Move
import com.dashbrains.stoneforge.raft.ReplicaMessage
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CompletionException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class MoveSimulationTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `reads and writes continue while a new node receives a range from a follower`() = withCluster { cluster ->
        val range = cluster.ranges.single()
        val leader = cluster.awaitLeader()
        val voters = leader.replica.committedMembers.votingNodeIds
        val source = voters.first { it != leader.id }
        val target = "n4"
        cluster.join(target)
        val destination = cluster.runningNode(target)
        assertTrue(destination.held.none { it.range.id == range.id })

        cluster.network.dropMessage = { from, to, rangeId, _ -> rangeId == range.id && (from == target || to == target) }
        val result = leader.changes.start(range.id, Move(source, target))
        assertTrue(cluster.loop.runUntil(10_000) { target in leader.replica.committedMembers.nodeIds })
        assertFalse(result.isDone)

        val acknowledged = mutableMapOf<Bytes, Bytes>()
        repeat(25) { index ->
            val key = Bytes.ofUtf8("key $index")
            val value = Bytes.ofUtf8("value $index")
            val probe = Bytes.ofUtf8("key 0")
            assertEquals(WriteResult.Applied, cluster.await(leader.store.put(key, value)))
            acknowledged[key] = value
            assertEquals(acknowledged.getValue(probe), cluster.await(leader.store.get(probe)))
        }
        assertFalse(result.isDone)

        cluster.network.dropMessage = { _, _, _, _ -> false }
        val read = leader.store.get(Bytes.ofUtf8("key 24"))
        val lastKey = Bytes.ofUtf8("last key")
        val lastValue = Bytes.ofUtf8("last value")
        val write = leader.store.put(lastKey, lastValue)
        assertEquals(Bytes.ofUtf8("value 24"), cluster.await(read))
        assertEquals(WriteResult.Applied, cluster.await(write))
        acknowledged[lastKey] = lastValue
        cluster.await(result)

        cluster.assertPlacement(voters - source + target)
        for ((key, value) in acknowledged) {
            assertEquals(value, cluster.await(destination.store.get(key, Consistency.EVENTUAL)))
        }
    }

    @Test
    fun `the leading source hands over the range to a ready voter before leaving`() = withCluster { cluster ->
        val range = cluster.ranges.single()
        val source = cluster.awaitLeader()
        val voters = source.replica.committedMembers.votingNodeIds
        val host = cluster.runningNodes.first { it.id in voters && it != source }
        val target = "n4"
        cluster.join(target)
        val key = Bytes.ofUtf8("key")
        val value = Bytes.ofUtf8("value")
        assertEquals(WriteResult.Applied, cluster.await(source.store.put(key, value)))

        cluster.await(host.changes.start(range.id, Move(source.id, target)))

        val expected = voters - source.id + target
        cluster.assertPlacement(expected)
        val handover = cluster.leadershipRequests.first { it.rangeId == range.id }
        assertTrue(handover.isVoter)
        assertTrue(handover.target in expected)
        assertEquals(handover.target, cluster.awaitLeader().id)
        assertEquals(value, cluster.await(cluster.runningNode(target).store.get(key)))
    }

    @Test
    fun `another call finishes after the leader and the node driving the move lose power`() {
        SimulatedCluster(seed = 4, directory, nodeCount = 5, copies = 3).use { cluster ->
            val range = cluster.ranges.single()
            val source = cluster.awaitLeader()
            val voters = source.replica.committedMembers.votingNodeIds
            val host = cluster.runningNodes.first { it.id !in voters }
            val target = "n6"
            cluster.join(target)
            assertTrue(cluster.loop.runUntil(10_000) { host.membership.nodes[target] != null })
            val firstKey = Bytes.ofUtf8("before the crash")
            val secondKey = Bytes.ofUtf8("after the crash")
            val value = Bytes.ofUtf8("value")
            assertEquals(WriteResult.Applied, cluster.await(source.store.put(firstKey, value)))

            cluster.network.dropMessage = { from, to, rangeId, _ -> rangeId == range.id && (from == target || to == target) }
            val interrupted = host.changes.start(range.id, Move(source.id, target))
            assertTrue(cluster.loop.runUntil(10_000) {
                cluster.runningNodes.filter { it.id in voters }.all { target in it.replica.committedMembers.nodeIds }
            })
            assertTrue(target !in source.replica.committedMembers.votingNodeIds)
            assertFalse(interrupted.isDone)

            cluster.crash(source.id)
            cluster.crash(host.id)
            assertTrue(interrupted.isDone)
            assertIs<StoreException.Unavailable>(assertFailsWith<CompletionException> { interrupted.join() }.cause)

            val nextLeader = cluster.awaitLeader()
            assertEquals(WriteResult.Applied, cluster.await(nextLeader.store.put(secondKey, value)))
            cluster.network.dropMessage = { _, _, _, _ -> false }
            cluster.await(nextLeader.changes.start(range.id, Move(source.id, target)))

            cluster.assertPlacement(voters - source.id + target)
            val destination = cluster.runningNode(target)
            for (key in listOf(firstKey, secondKey)) assertEquals(value, cluster.await(destination.store.get(key)))
        }
    }

    @Test
    fun `a range with one copy changes leaders and moves the acknowledged data`() {
        SimulatedCluster(seed = 2, directory, copies = 1).use { cluster ->
            val range = cluster.ranges.single()
            cluster.awaitRegistration()
            val source = cluster.runningNodes.single { it.replicas.ranges == listOf(range) }
            val host = cluster.runningNodes.first { it != source }
            val destination = cluster.runningNodes.single { it != source && it != host }
            val key = Bytes.ofUtf8("before")
            val value = Bytes.ofUtf8("value")
            assertEquals(WriteResult.Applied, cluster.await(source.store.put(key, value)))

            cluster.await(host.changes.start(range.id, Move(source.id, destination.id)))

            cluster.assertPlacement(setOf(destination.id))
            assertTrue(destination.replica.isLeading)
            val handover = cluster.leadershipRequests.single { it.rangeId == range.id }
            assertEquals(destination.id, handover.target)
            assertTrue(handover.isVoter)
            val lastKey = Bytes.ofUtf8("after")
            assertEquals(WriteResult.Applied, cluster.await(host.store.put(lastKey, value)))
            for (written in listOf(key, lastKey)) assertEquals(value, cluster.await(destination.store.get(written)))
        }
    }

    @Test
    fun `a delayed move request cannot remove the learner of a newer move`() = withCluster { cluster ->
        val leader = cluster.awaitLeader()
        val follower = cluster.runningNodes.first { it != leader }
        val later = Move(leader.id, "n4")
        val earlier = Move(leader.id, "n5")
        val delayed = ReplicaMessage.MembersRequest(1, earlier, membersIndex = 0)

        assertEquals(MembersStep.AddLearner(later.to), cluster.await(leader.replica.advance(later)))
        leader.replica.receive(follower.id, delayed)

        assertFalse(cluster.loop.runUntil(2_000) { later.to !in leader.replica.effectiveMembers.nodeIds })
    }

    private fun SimulatedCluster.assertPlacement(voters: Set<String>) {
        assertTrue(loop.runUntil(10_000) {
            voters.all { id ->
                node(id)?.held?.any { replica ->
                    replica.range == ranges.single() && replica.committedMembers.nodeIds == voters && replica.committedMembers.votingNodeIds == voters
                } == true
            }
        }, "the expected voters did not commit the new placement: $voters")
    }

    private fun withCluster(test: (SimulatedCluster) -> Unit) = SimulatedCluster(seed = 1, directory).use(test)
}
