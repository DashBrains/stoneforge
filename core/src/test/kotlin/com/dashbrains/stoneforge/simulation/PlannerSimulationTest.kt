package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.raft.MembersPlan
import com.dashbrains.stoneforge.raft.Move
import com.dashbrains.stoneforge.raft.Replacement
import com.dashbrains.stoneforge.storage.KeyRange
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

private const val LOST_AFTER_MILLIS = 20_000L

/** Clusters in which nobody asks for a change. The node that leads the list of the nodes plans them. */
class PlannerSimulationTest {

    @TempDir
    lateinit var directory: Path

    private val splitKeys = listOf("c", "f", "k", "p", "u").map(Bytes::ofUtf8)
    private val keys = ('a'..'z').map { Bytes.ofUtf8("$it") }

    @Test
    fun `a node that joins gets its share of the data`() = withCluster(nodeCount = 3) { cluster ->
        cluster.join("n4")

        cluster.awaitSpread(cluster.nodeIds.toSet())

        cluster.requireFullCopies(keys)
        assertTrue(contentsOf(cluster.runningNode("n4")).isNotEmpty())
        cluster.requireNoMoreChanges()
    }

    @Test
    fun `nothing is planned while a node restarts or has nowhere to go`() = withCluster(nodeCount = 3) { cluster ->
        cluster.crash("n2")
        cluster.loop.runFor(4 * LOST_AFTER_MILLIS)
        cluster.start("n2")
        cluster.loop.runFor(4 * LOST_AFTER_MILLIS)

        assertEquals(emptyList(), cluster.plans)
        cluster.requireFullCopies(keys)
    }

    @Test
    fun `a lost node is replaced, but not before its time is up`() = withCluster(nodeCount = 5) { cluster ->
        cluster.awaitSpread(cluster.nodeIds.toSet())
        val before = cluster.plans.size
        cluster.lose("n2")

        cluster.loop.runFor(LOST_AFTER_MILLIS - 3_000)
        assertEquals(before, cluster.plans.size, "${cluster.plans}")

        cluster.awaitSpread(cluster.nodeIds.toSet())
        assertTrue(cluster.plans.drop(before).any { it is Replacement && it.old == "n2" })
        for (key in keys) assertTrue(cluster.runningNodes.count { node -> contentsOf(node).any { it.key == key } } == 3)
    }

    @Test
    fun `a node that comes back after its replacement deletes its old copies and gets data again`() = withCluster(nodeCount = 4) { cluster ->
        cluster.awaitSpread(cluster.nodeIds.toSet())
        val held = cluster.runningNode("n3").replicas.ranges.map(KeyRange::id)
        cluster.crash("n3")
        cluster.awaitSpread(setOf("n1", "n2", "n4"))

        val before = cluster.plans.size
        cluster.start("n3")
        assertTrue(held.any { id -> cluster.keeps("n3", id) }, "the node has lost its disk")
        cluster.awaitSpread(cluster.nodeIds.toSet())

        cluster.requireFullCopies(keys)
        val moves = cluster.plans.drop(before).filterIsInstance<Move>()
        assertTrue(moves.isNotEmpty() && moves.any { it.to == "n3" }, "$moves")
        val numbers = cluster.runningNode("n3").held.map { it.id.number }
        assertTrue(numbers.all { it > 0 }, "an old copy is in use again: $numbers")
    }

    @Test
    fun `another node goes on when the planning node loses power in the middle of its changes`() = withCluster(nodeCount = 5) { cluster ->
        cluster.lose("n5")
        val planners = mutableSetOf<String>()

        repeat(3) {
            val before = cluster.plans.size
            assertTrue(cluster.loop.runUntil(120_000) { cluster.plans.size > before }, "nothing was planned after $planners")
            cluster.loop.runFor(200 + cluster.random.nextLong(1_500))
            val host = cluster.upkeep.plannedChanges.last().host
            planners += host
            cluster.crash(host)
            cluster.loop.runFor(8_000)
            cluster.start(host)
        }
        cluster.awaitSpread(cluster.nodeIds.toSet())

        assertTrue(planners.size > 1, "only $planners planned changes")
    }

    @Test
    fun `a move whose target dies does not leave the range with a dead member`() = withCluster(nodeCount = 3) { cluster ->
        cluster.network.dropMessage = { from, to, _, _ -> from == "n4" || to == "n4" }
        cluster.join("n4")
        val isAdded = { cluster.runningNodes.any { node -> node.held.any { "n4" in it.committedMembers.nodeIds } } }
        assertTrue(cluster.loop.runUntil(60_000, isAdded), "no range began to move")

        cluster.lose("n4")
        cluster.network.dropMessage = { _, _, _, _ -> false }
        cluster.awaitSpread(cluster.nodeIds.toSet())
        assertTrue(!isAdded())

        // Its place is free for another node.
        cluster.join("n5")
        cluster.awaitSpread(cluster.nodeIds.toSet())
    }

    @Test
    fun `a planning node that is cut off with a minority stops and changes nothing`() = withCluster(nodeCount = 5) { cluster ->
        cluster.awaitSpread(cluster.nodeIds.toSet())
        // Its move cannot end, so it is still running when the network splits.
        cluster.network.dropMessage = { from, to, _, _ -> from == "n6" || to == "n6" }
        val before = cluster.plans.size
        cluster.join("n6")
        assertTrue(cluster.loop.runUntil(60_000) { cluster.plans.size > before })
        cluster.loop.runFor(1_000)
        val running = cluster.upkeep.plannedChanges.filterNot { it.result.isDone }
        val planner = running.first().host

        // With a second voter of the internal range on its side, the planner would go on leading it.
        val voters = checkNotNull(cluster.node(planner)?.replicas?.cluster).effectiveMembers.votingNodeIds
        cluster.isolate(setOf(planner, cluster.nodeIds.first { it !in voters }))
        val splitAt = cluster.loop.nowMillis
        cluster.loop.runFor(10_000)
        assertTrue(running.all { it.result.isDone }, "$planner goes on without a majority")
        cluster.loop.runFor(6 * LOST_AFTER_MILLIS)

        val later = cluster.upkeep.plannedChanges.filter { it.startMillis > splitAt + 1_000 }
        assertTrue(later.none { it.host == planner }, "$planner plans without a majority")
        assertTrue(later.any { it.isDone }, "the majority did not go on")

        cluster.network.dropMessage = { _, _, _, _ -> false }
        cluster.heal()
        cluster.awaitSpread(cluster.nodeIds.toSet())
        cluster.requireFullCopies(keys)
    }

    @Test
    fun `a node that is removed gives all its ranges away, also those that it leads, and stops`() = withCluster(nodeCount = 5) { cluster ->
        val leaving = checkNotNull(cluster.lastLeaderOf(KeyRange.CLUSTER)).id
        cluster.awaitCall { it.membership.registry.leave(leaving) }

        cluster.awaitSpread(cluster.nodeIds.toSet() - leaving)

        assertTrue(cluster.loop.runUntil(20_000) { cluster.runningNodes.all { it.membership.nodes[leaving]?.isRemoved == true } })
        assertTrue(cluster.loop.runUntil(10_000) { !cluster.runningNode(leaving).isRunning })
        cluster.retire(leaving)
        for (key in keys) assertTrue(cluster.runningNodes.count { node -> contentsOf(node).any { it.key == key } } == 3)
        cluster.requireNoMoreChanges()
    }

    /** The planner waits 30 seconds for a node that is out of reach and leaves, and not until it would count as lost otherwise. */
    @Test
    fun `a dead node that is removed is replaced early`() = withCluster(nodeCount = 5, lostAfter = Duration.ofHours(5)) { cluster ->
        cluster.lose("n4")
        cluster.loop.runFor(120_000)
        assertEquals(emptyList(), cluster.plans)

        cluster.awaitCall { it.membership.registry.leave("n4") }
        cluster.awaitSpread(cluster.nodeIds.toSet())
        assertTrue(cluster.loop.runUntil(20_000) { cluster.runningNodes.all { it.membership.nodes["n4"]?.isRemoved == true } })
    }

    @Test
    fun `a founder that is removed before it has registered gives its ranges away first`() = SimulatedCluster(
        seed = 1, directory, nodeCount = 5, splitKeys, balanceLeaders = true, copies = 3, replaceLostNodesAfter = Duration.ofHours(5),
    ).use { cluster ->
        cluster.crash("n3")
        assertTrue(cluster.loop.runUntil(30_000) { cluster.runningNodes.all { it.membership.nodes.nodes.size == 4 } })
        cluster.awaitCall { it.membership.registry.leave("n3") }
        cluster.start("n3")
        for (key in keys) cluster.store(key)

        cluster.awaitSpread(cluster.nodeIds.toSet() - "n3")
        assertTrue(cluster.plans.any { it is Move && it.from == "n3" }, "${cluster.plans}")
        assertTrue(cluster.loop.runUntil(20_000) { cluster.runningNodes.all { it.membership.nodes["n3"]?.isRemoved == true } })
    }

    /** The founder accepts messages, but the others refuse its own. */
    @Test
    fun `a founder that lost its data before it had registered can be removed while it runs`() = removeEmptiedFounder { cluster ->
        // The others still have the reports of the founder from before. It holds a range that they split while it was away.
        for (key in listOf("b", "e", "h", "m", "s", "w")) cluster.awaitCall { it.store.split(Bytes.ofUtf8(key)) }
    }

    @Test
    fun `nobody needs to have seen a report of a founder to remove it`() = removeEmptiedFounder { cluster ->
        for (id in cluster.nodeIds.toList()) {
            cluster.crash(id)
            cluster.start(id)
            cluster.loop.runFor(15_000)
        }
    }

    private fun removeEmptiedFounder(whileItIsAway: (SimulatedCluster) -> Unit) = SimulatedCluster(
        seed = 1, directory, nodeCount = 5, splitKeys, balanceLeaders = true, copies = 3, replaceLostNodesAfter = Duration.ofMinutes(30),
    ).use { cluster ->
        cluster.isRegistrationPaused = true
        cluster.loop.runFor(10_000)
        cluster.lose("n3")
        cluster.isRegistrationPaused = false
        assertTrue(cluster.loop.runUntil(30_000) { cluster.runningNodes.all { it.membership.nodes.nodes.size == 4 } })
        for (key in keys) cluster.store(key)
        whileItIsAway(cluster)
        cluster.startOutside("n3")
        cluster.loop.runFor(10_000)

        cluster.awaitCall { it.membership.registry.leave("n3") }

        assertTrue(cluster.loop.runUntil(300_000) { cluster.runningNodes.all { it.membership.nodes["n3"]?.isRemoved == true } })
        cluster.awaitSpread(cluster.nodeIds.toSet())
    }

    @Test
    fun `a split in the middle of a move leaves no member behind`() = withCluster(nodeCount = 3) { cluster ->
        cluster.network.dropMessage = { from, to, _, _ -> from == "n4" || to == "n4" }
        cluster.join("n4")
        val movedRange = { cluster.runningNodes.flatMap { it.replicas.all }.firstOrNull { "n4" in it.committedMembers.nodeIds }?.range }
        assertTrue(cluster.loop.runUntil(120_000) { movedRange() != null }, "no range of the keys began to move")
        val moved = checkNotNull(movedRange())
        val middle = keys.filter { it in moved && it > moved.start }.let { it[it.size / 2] }

        cluster.awaitCall { it.store.split(middle) }
        val upper = cluster.runningNodes.first { it.id != "n4" }.replicas.all.first { it.range.start == middle }
        assertTrue("n4" in upper.committedMembers.nodeIds, "the split came before or after the move")
        assertNotEquals(moved.id, upper.range.id)
        cluster.network.dropMessage = { _, _, _, _ -> false }

        cluster.awaitSpread(cluster.nodeIds.toSet())
        cluster.requireFullCopies(keys)
    }

    private val SimulatedCluster.plans: List<MembersPlan> get() = upkeep.plannedChanges.map { it.plan }

    /** A move back and forth would show here. */
    private fun SimulatedCluster.requireNoMoreChanges() {
        val before = plans.size
        loop.runFor(120_000)
        assertEquals(emptyList(), plans.drop(before))
    }

    private fun withCluster(nodeCount: Int, lostAfter: Duration = Duration.ofMillis(LOST_AFTER_MILLIS), test: (SimulatedCluster) -> Unit) = SimulatedCluster(
        seed = 1, directory, nodeCount, splitKeys, balanceLeaders = true, copies = 3, replaceLostNodesAfter = lostAfter,
    ).use { cluster ->
        cluster.awaitRegistration()
        for (key in keys) cluster.store(key)
        test(cluster)
    }
}
