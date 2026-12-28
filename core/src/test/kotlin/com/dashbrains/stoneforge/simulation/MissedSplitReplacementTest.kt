package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.raft.ReplacementStep
import com.dashbrains.stoneforge.storage.KeyRange
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A node that was away during a split needs the data of both halves, and the leader of the lower one can lack the upper one. */
class MissedSplitReplacementTest {

    @TempDir
    lateinit var directory: Path

    /**
     * Five nodes, one of them dead and one down. The upper range has a majority only with the node that was
     * away. That one gets the upper range together with the lower one, whose leader is the new node, which
     * does not hold the upper one yet.
     */
    @Test
    fun `a node that missed a split gets both ranges although the new node leads the lower one`() = SimulatedCluster(seed = 1, directory, nodeCount = 5).use { cluster ->
        val lower = bytes("a")
        val upper = bytes("z")
        val lowerId = cluster.ranges.single().id
        val dead = cluster.awaitLeader().id
        val (away, down) = cluster.nodeIds - dead
        cluster.isolate(setOf(away))
        cluster.await(cluster.awaitLeader().store.split(bytes("m")))
        val holders = { cluster.runningNodes.filter { it.id != away && it.id != "n6" } }
        repeat(30) { for (key in listOf(lower, upper)) cluster.await(holders().first().store.put(key, bytes("value"))) }
        cluster.lose(dead)
        cluster.join("n6")

        val replacement = SimulatedReplacement(cluster, dead, "n6")
        replacement.afterStep = { rangeId, step -> if (rangeId == lowerId && step is ReplacementStep.Promote) replacement.isPaused = true }
        // The node that is away does not know both ranges, so it must not run the replacement.
        replacement.hostIds = { holders().map { it.id } }
        replacement.start()
        assertTrue(cluster.loop.runUntil(60_000) { replacement.isPaused }, "stopped after ${replacement.steps}")
        assertEquals(setOf(KeyRange.CLUSTER.id, lowerId), replacement.steps.map { it.first }.toSet())
        assertTrue(cluster.loop.runUntil(30_000) { cluster.lastLeadOf(lowerId)?.first == "n6" || handOver(cluster, lowerId, "n6") }, "the new node does not lead")

        cluster.crash(down)
        cluster.heal()

        val returned = checkNotNull(cluster.node(away))
        assertTrue(cluster.loop.runUntil(60_000) { returned.replicas.ranges.size == 2 }, "the node that was away never got the upper range")
        assertEquals("n6", cluster.lastLeadOf(lowerId)?.first, "another node led the lower range meanwhile")
        cluster.loop.runFor(5_000)
        for (key in listOf(lower, upper)) assertEquals(bytes("value"), returned.store.get(key, Consistency.EVENTUAL).join())
        cluster.store(upper)

        cluster.start(down)
        replacement.isPaused = false
        cluster.finish(replacement)
        cluster.requireFullCopies(listOf(lower, upper))
    }

    /** Asks for the hand-over once a second. Returns `false`, because it takes some time. */
    private fun handOver(cluster: SimulatedCluster, rangeId: Long, target: String): Boolean {
        val leader = cluster.lastLeadOf(rangeId)?.first?.let(cluster::node) ?: return false
        if (cluster.loop.nowMillis >= nextHandOver) {
            nextHandOver = cluster.loop.nowMillis + 1_000
            leader.replicas[rangeId].transferLeadershipTo(target)
        }

        return false
    }

    private var nextHandOver = 0L

    private fun bytes(text: String) = Bytes.ofUtf8(text)
}
