package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.raft.MembersStep
import com.dashbrains.stoneforge.raft.Move
import com.dashbrains.stoneforge.raft.Replacement
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.RangeList
import com.dashbrains.stoneforge.storage.copyAfterPowerLoss
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A node that missed a split is a first member of the upper range without knowing it. If it leaves the lower range before
 * it has caught up, it never applies the split. It has to get the upper range from the reports of the others. A move waits for
 * such a node. Only a replacement can remove it, because that takes the node for lost.
 */
class MissedSplitRemovalTest {

    @TempDir
    lateinit var directory: Path

    private val lowerKey = Bytes.ofUtf8("a")
    private val upperKey = Bytes.ofUtf8("z")
    private val splitKey = Bytes.ofUtf8("m")

    @Test
    fun `a node that missed a split and lost the lower range gets the upper one`() = withCluster { cluster ->
        val lower = cluster.ranges.single()
        val away = cluster.founders.first { it != cluster.awaitLeader().id && cluster.keeps(it, lower.id) }
        cluster.isolate(setOf(away))
        val upper = split(cluster, away)
        cluster.replaceIn(lower.id, away, "n4")

        cluster.heal()
        cluster.awaitDeletion(away, lower.copy(end = splitKey))
        requireServed(cluster, away, upper)
        cluster.crash(away)
        cluster.start(away)
        requireServed(cluster, away, upper)
        cluster.requireFullCopies(listOf(lowerKey, upperKey))
    }

    @Test
    fun `a move waits until the old node has applied the split`() = withCluster { cluster ->
        val lower = cluster.ranges.single()
        val away = cluster.founders.first { it != cluster.awaitLeader().id && cluster.keeps(it, lower.id) }
        cluster.isolate(setOf(away))
        split(cluster, away)
        cluster.advanceUntil(lower.id, Move(away, "n4")) { it is MembersStep.Wait && "has not applied the last split" in it.reason }
        cluster.loop.runFor(10_000)
        assertIs<MembersStep.Wait>(cluster.moveStep(lower.id, away, "n4"))

        cluster.heal()
        cluster.move(lower.id, away, "n4")
        cluster.awaitDeletion(away, lower.copy(end = splitKey))
        assertTrue(cluster.runningNode(away).servesItself(upperKey), "$away lost the upper range together with the lower one")
        cluster.requireFullCopies(listOf(lowerKey, upperKey))
    }

    /** No node that keeps the lower range has the upper one anymore, so nobody can send both. The upper range had to give up the node first. */
    @Test
    fun `a node that missed a split catches up after the upper range has moved away from the others`() = withCluster(nodeCount = 6) { cluster ->
        val lower = cluster.ranges.single()
        val away = cluster.founders.first { it != cluster.awaitLeader().id && cluster.keeps(it, lower.id) }
        val others = cluster.founders.filter { it != away && cluster.keeps(it, lower.id) }
        cluster.isolate(setOf(away))
        val upper = split(cluster, away)
        cluster.replaceIn(upper.id, away, "n4")
        for ((old, new) in others.zip(listOf("n5", "n6"))) {
            cluster.move(upper.id, old, new)
            cluster.awaitDeletion(old, upper)
        }
        // The log no longer holds the split.
        repeat(60) { cluster.store(lowerKey) }

        cluster.heal()
        assertTrue(cluster.loop.runUntil(20_000) { cluster.runningNode(away).replicas[lower.id].range.end == splitKey && cluster.runningNode(away).servesItself(lowerKey) })
        assertFalse(cluster.keeps(away, upper.id))
        cluster.requireFullCopies(listOf(lowerKey, upperKey))
    }

    /**
     * The two that lack the upper range are a majority of its voters. They would make an empty range of it if one of them could lead.
     */
    @Test
    fun `two of three nodes that missed a split do not lead the upper range without its data`() = withCluster { cluster ->
        val lower = cluster.ranges.single()
        val informed = cluster.awaitLeader().id
        val (late, away) = cluster.founders.filter { it != informed && cluster.keeps(it, lower.id) }
        // The log of the range starts behind this change, so that no later one but the next can tell a node that the split is committed.
        cluster.advanceUntil(lower.id, Replacement(away, "n4")) { it == MembersStep.AddLearner("n4") }
        repeat(30) { cluster.store(lowerKey) }
        assertTrue(cluster.loop.runUntil(10_000) { cluster.runningNode("n4").servesItself(lowerKey) })

        cluster.isolate(setOf(away))
        val upper = splitWithout(cluster, late) {
            split(cluster, away).also { cluster.advanceUntil(lower.id, Replacement(away, "n4")) { it == MembersStep.Remove(away) } }
        }
        cluster.replaceIn(lower.id, away, "n4")
        cluster.replaceIn(lower.id, late, "n5")

        // The informed node tells the two of the upper range, but none of its data reaches them.
        cluster.network.dropMessage = { from, to, rangeId, _ -> rangeId == upper.id && informed in setOf(from, to) }
        cluster.start(late)
        cluster.heal()
        for (id in listOf(late, away)) cluster.awaitDeletion(id, lower.copy(end = splitKey))
        assertTrue(cluster.loop.runUntil(10_000) { listOf(late, away).all { cluster.keeps(it, upper.id) } })
        cluster.loop.runFor(30_000)
        for (id in listOf(late, away)) {
            assertFalse(cluster.lastLeadOf(upper.id)?.first == id, "$id leads the upper range without its data")
            assertEquals(false, RangeList.find(cluster.runningNode(id).database, upper.id)?.isUsable)
        }

        cluster.network.dropMessage = { _, _, _, _ -> false }
        for (id in listOf(late, away)) requireServed(cluster, id, upper)
        // The upper range still has the learner from before the split.
        cluster.replaceIn(upper.id, "n4", "n5")
        cluster.awaitDeletion("n4", upper)
        cluster.requireFullCopies(listOf(lowerKey, upperKey))
    }

    /**
     * Runs [change], which cuts a range, while the node [late] only stores the log. Its power fails each time it applies the split and before
     * that is on the disk. Leaves the node down.
     */
    private fun splitWithout(cluster: SimulatedCluster, late: String, change: () -> KeyRange): KeyRange {
        var isNeeded = true
        var crashCount = 0
        cluster.onReplicaOpened = onReplicaOpened@{ node, range ->
            if (node.id != late || range.start != splitKey) return@onReplicaOpened

            val beforeSync = directory.resolve("disk-${crashCount++}")
            node.database.copyAfterPowerLoss(node.databaseDirectory, beforeSync)
            cluster.loop.after(0) {
                cluster.crash(late)
                cluster.diskOf(late).toFile().deleteRecursively()
                Files.move(beforeSync, cluster.diskOf(late))
                cluster.loop.after(200) { if (isNeeded) cluster.start(late) }
            }
        }
        val upper = change()
        isNeeded = false
        cluster.crash(late)
        cluster.onReplicaOpened = { _, _ -> }

        assertTrue(crashCount > 0, "$late never applied the split")
        NodeDatabase.open(cluster.diskOf(late)).use { assertNull(RangeList.find(it, upper.id), "$late kept the split") }

        return upper
    }

    /** Fills both halves and returns the upper one. The node [away] hears nothing of it. */
    private fun split(cluster: SimulatedCluster, away: String): KeyRange {
        for (key in listOf(lowerKey, upperKey)) cluster.store(key)
        cluster.awaitCall { it.store.split(splitKey) }
        val find = { cluster.runningNodes.filter { it.id != away }.flatMap { it.replicas.ranges }.find { it.start == splitKey } }
        assertTrue(cluster.loop.runUntil(5_000) { find() != null })

        return checkNotNull(find())
    }

    private fun requireServed(cluster: SimulatedCluster, id: String, upper: KeyRange) {
        assertTrue(cluster.loop.runUntil(20_000) { cluster.keeps(id, upper.id) && cluster.runningNode(id).servesItself(upperKey) }, "$id does not serve the upper range")

        val node = cluster.runningNode(id)
        assertEquals(0, node.replicas[upper.id].id.number)
        assertEquals(Bytes.ofUtf8("value"), node.store.get(upperKey, Consistency.EVENTUAL).join())
    }

    private fun SimulatedCluster.replaceIn(rangeId: Long, old: String, new: String) = advanceUntil(rangeId, Replacement(old, new)) { it is MembersStep.Done }

    private fun withCluster(nodeCount: Int = 5, test: (SimulatedCluster) -> Unit) =
        SimulatedCluster(seed = 1, Files.createTempDirectory(directory, "cluster"), nodeCount, copies = 3).use(test)
}
