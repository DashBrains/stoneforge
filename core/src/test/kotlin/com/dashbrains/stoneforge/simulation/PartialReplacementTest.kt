package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.raft.Replacement
import com.dashbrains.stoneforge.raft.ReplacementStep
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.storage.KeyRange
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Replaces a node while three of five nodes keep each range, and looks at how the new node gets its replicas. */
class PartialReplacementTest {

    @TempDir
    lateinit var directory: Path

    /** The nodes n4 and n5 keep neither the first range nor the list of nodes, and the new node keeps nothing at first. */
    @Test
    fun `a node replaces another one in ranges that it does not have`() = withCluster(listOf("b", "c", "d", "e")) { cluster ->
        val keys = listOf("a", "b", "c", "d", "e").map(::bytes)
        keys.forEach(cluster::store)
        cluster.awaitRegistration()
        cluster.lose("n1")
        cluster.join(NEW_NODE)
        val replacement = SimulatedReplacement(cluster, "n1", NEW_NODE)
        replacement.hostIds = { listOf("n4") }
        replacement.start()
        cluster.finish(replacement)

        // The placement gives n1 the list of nodes and three of the five ranges.
        val changed = replacement.steps.map { it.first }.toSet()
        assertEquals(setOf(KeyRange.CLUSTER.id, cluster.ranges[0].id, cluster.ranges[3].id, cluster.ranges[4].id), changed)
        cluster.requireFullCopies(keys)
        assertEquals(changed, cluster.runningNode(NEW_NODE).held.map { it.range.id }.toSet())
    }

    /** The node that runs the call has no replica of the list, so it learns from a remote read that the range has no leader. */
    @Test
    fun `a replacement waits while the list of nodes is unavailable`() = withCluster { cluster ->
        cluster.store(bytes("a"))
        cluster.awaitRegistration()
        cluster.lose("n1")
        cluster.join(NEW_NODE)
        val replacement = SimulatedReplacement(cluster, "n1", NEW_NODE)
        replacement.hostIds = { listOf("n4") }
        val last = cluster.ranges.single().id
        replacement.afterStep = { rangeId, step ->
            if (rangeId == last && step is ReplacementStep.Promote) cluster.network.silentRanges = setOf(KeyRange.CLUSTER.id)
        }
        replacement.start()
        cluster.loop.runFor(25_000)
        assertTrue(replacement.progress.any { (_, text) -> "waiting for the range to be available" in text }, "${replacement.progress}")

        cluster.network.silentRanges = emptySet()
        cluster.finish(replacement)
        cluster.requireFullCopies(listOf(bytes("a")))
    }

    @Test
    fun `a split at any moment of the replacement leaves no range with the dead node`() = (-1..2).toList().parallelStream().forEach { stepNumber ->
        withCluster { cluster ->
            val keys = cluster.splitAndFill()
            val dead = cluster.loseLeader()
            cluster.join(NEW_NODE)
            val first = cluster.ranges.single().id
            val replacement = SimulatedReplacement(cluster, dead, NEW_NODE)
            val split = { cluster.runningNode("n5").store.split(bytes("c")) }
            var result = if (stepNumber < 0) split() else null
            replacement.afterStep = { rangeId, _ -> if (rangeId == first && replacement.stepsIn(first).size == stepNumber + 1) result = split() }
            replacement.start()

            cluster.finish(replacement)
            cluster.await(checkNotNull(result))
            cluster.loop.runFor(3_000)
            assertEquals(5, cluster.finalReplicas().size)
            cluster.requireFullCopies(keys)
        }
    }

    /** What the node writes before it opens a replica has to be enough to go on, and must not look like an empty range. */
    @Test
    fun `the new node goes on after each power loss right after it stored a new range`() = withCluster { cluster ->
        val keys = cluster.splitAndFill()
        val dead = cluster.loseLeader()
        cluster.join(NEW_NODE)
        val crashed = mutableSetOf<Long>()
        cluster.onReplicaOpened = { node, range ->
            // In a task of its own, but before the first task of the replica.
            if (node.id == NEW_NODE && crashed.add(range.id)) cluster.loop.after(0) {
                cluster.crash(NEW_NODE)
                cluster.loop.after(200) {
                    cluster.start(NEW_NODE)
                    val replica = cluster.runningNode(NEW_NODE).held.single { it.range.id == range.id }
                    assertFalse(replica.canServe, "an empty replica serves after the restart")
                }
            }
        }

        cluster.finish(cluster.replace(dead, NEW_NODE))
        assertEquals(4, crashed.size)
        cluster.requireFullCopies(keys)
    }

    @Test
    fun `a new node gets the upper half of a split before the lower one`() = withSplitRange { cluster, dead, lower, upper ->
        cluster.replaceIn(upper, dead)
        val new = cluster.runningNode(NEW_NODE)
        assertEquals(listOf(upper), new.held.map { it.range.id })

        cluster.replaceIn(lower, dead)
        assertEquals(setOf(lower, upper), new.held.map { it.range.id }.toSet())
    }

    /** The new node opens the range as it was before the split. It has to shrink before the upper half fits in. */
    @Test
    fun `a new node opens a range before it is split and then gets both halves`() = withCluster { cluster ->
        val key = bytes("a")
        cluster.store(key)
        cluster.store(bytes("n"))
        val range = cluster.ranges.single()
        val dead = cluster.loseLeader()
        cluster.join(NEW_NODE)
        val new = cluster.runningNode(NEW_NODE)
        cluster.network.dropMessage = { _, to, _, message -> to == NEW_NODE && message is ReplicaMessage.Data }
        assertEquals(ReplacementStep.AddLearner(NEW_NODE), cluster.step(range.id, dead))
        assertTrue(cluster.loop.runUntil(5_000) { new.held.isNotEmpty() })
        assertEquals(null, new.held.single().range.end)

        cluster.awaitCall { it.store.split(bytes("m")) }
        val upper = cluster.awaitRangeAt("m")
        // It is a member of the upper half from the start, like of the range that was cut.
        assertIs<ReplacementStep.Wait>(cluster.step(upper, dead))
        cluster.loop.runFor(3_000)
        assertEquals(listOf(range.id), new.held.map { it.range.id }, "the new node opened a range over the keys of another one")

        cluster.network.dropMessage = { _, _, _, _ -> false }
        assertTrue(cluster.loop.runUntil(10_000) { new.held.size == 2 }, "the upper half did not come: ${new.held.map { it.range.label }}")
        assertEquals(bytes("m"), new.held.single { it.range.id == range.id }.range.end)
        for (id in listOf(range.id, upper)) cluster.replaceIn(id, dead)
        cluster.finish(cluster.replace(dead, NEW_NODE))
        cluster.requireFullCopies(listOf(key, bytes("n")))
    }

    /** The node has a replica of the range by then, which knows nothing of the call. */
    @Test
    fun `an answer still arrives after the range has come to the node that asked`() = withCluster { cluster ->
        val key = bytes("a")
        cluster.store(key)
        val range = cluster.ranges.single()
        val dead = cluster.runningNodes.first { it.replicas.ranges.isNotEmpty() && it != cluster.awaitLeader() }.id
        cluster.lose(dead)
        cluster.join(NEW_NODE)
        val new = cluster.runningNode(NEW_NODE)
        assertTrue(cluster.loop.runUntil(5_000) { new.replicas.locations[range.id]?.leader != null })
        val leader = cluster.awaitLeader()
        var hasAnswered = false
        cluster.extraDelayMillis = { from, to -> if (from == leader.id && to == NEW_NODE && !hasAnswered) 6_000 else 0 }
        // The network looks the delay up after this, so the answer is late and nothing after it is.
        cluster.traffic.onSend = { from, to, _, message ->
            if (from == leader.id && to == NEW_NODE && message is ReplicaMessage.ChangeAnswer) cluster.loop.after(0) { hasAnswered = true }
        }

        val write = new.store.put(key, bytes("late"))
        assertTrue(cluster.loop.runUntil(1_000) { hasAnswered })
        assertEquals(ReplacementStep.AddLearner(NEW_NODE), cluster.step(range.id, dead))
        assertTrue(cluster.loop.runUntil(4_500) { new.held.any { it.range.id == range.id && it.canServe } }, "the range did not come in time")
        assertFalse(write.isDone)

        assertTrue(cluster.loop.runUntil(7_000, write::isDone))
        assertEquals(WriteResult.Applied, write.join())
        assertEquals(bytes("late"), cluster.await(new.store.get(key)))
    }

    private fun withSplitRange(test: (cluster: SimulatedCluster, dead: String, lower: Long, upper: Long) -> Unit) = withCluster { cluster ->
        val keys = listOf(bytes("a"), bytes("n"))
        keys.forEach(cluster::store)
        cluster.awaitCall { it.store.split(bytes("m")) }
        val upper = cluster.awaitRangeAt("m")
        val dead = cluster.loseLeader()
        cluster.join(NEW_NODE)

        test(cluster, dead, cluster.ranges.single().id, upper)
        cluster.finish(cluster.replace(dead, NEW_NODE))
        cluster.requireFullCopies(keys)
    }

    /** Takes all steps in one range and leaves the others alone. */
    private fun SimulatedCluster.replaceIn(rangeId: Long, dead: String) {
        repeat(200) {
            if (step(rangeId, dead) is ReplacementStep.Done) return
            loop.runFor(200)
        }

        error("the range is not complete")
    }

    private fun SimulatedCluster.step(rangeId: Long, dead: String): ReplacementStep =
        awaitCall { it.replicas.advance(rangeId, Replacement(dead, NEW_NODE)) }

    /** Returns the ID of the range that starts at [key] once every node knows it. */
    private fun SimulatedCluster.awaitRangeAt(key: String): Long {
        val find = { node: SimulatedNode -> node.replicas.locations.all.find { !it.range.isCluster && it.range.start == bytes(key) }?.range?.id }
        assertTrue(loop.runUntil(5_000) { runningNodes.all { find(it) != null } })

        return checkNotNull(find(runningNodes.first()))
    }

    private fun withCluster(splitKeys: List<String> = emptyList(), test: (SimulatedCluster) -> Unit) = SimulatedCluster(
        seed = 1, Files.createTempDirectory(directory, "cluster"), nodeCount = 5, splitKeys = splitKeys.map(::bytes), copies = 3,
    ).use(test)

    private fun bytes(value: String) = Bytes.ofUtf8(value)
}
