package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.raft.put
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertTrue

/** How long after a step the power fails. The data takes about 150 ms, and the first answers to a heartbeat up to a second. */
private val CRASH_DELAYS_MILLIS = listOf(0L, 40, 150, 600)

/** Each lies in another range. */
private val RANGE_PREFIXES = listOf("a", "h", "p")

/** Cuts the power of nodes at every step of a replacement while clients write. The three nodes start with one range. */
class ReplacementCrashTest {

    @TempDir
    lateinit var directory: Path

    private enum class Victim { LEADER, FOLLOWER, NEW_NODE, ALL }

    @Test
    fun `goes on after a crash of the leader at every step`() = crashAtEveryStep(Victim.LEADER)

    @Test
    fun `goes on after a crash of the other old node at every step`() = crashAtEveryStep(Victim.FOLLOWER)

    @Test
    fun `goes on after a crash of the new node at every step`() = crashAtEveryStep(Victim.NEW_NODE)

    @Test
    fun `goes on after a crash of all nodes at every step`() = crashAtEveryStep(Victim.ALL)

    /** The replacement has to finish, and every acknowledged write has to be on all nodes at the end. */
    private fun crashAtEveryStep(victim: Victim) {
        val moments = (-1..2).flatMap { step -> CRASH_DELAYS_MILLIS.map { step to it } }

        moments.parallelStream().forEach { (stepNumber, delay) ->
            try {
                SimulatedCluster(seed = 1, Files.createTempDirectory(directory, "cluster")).use { crashDuringReplacement(it, victim, stepNumber, delay) }
            } catch (failure: Throwable) {
                throw AssertionError("$victim crashes $delay ms after step $stepNumber: ${failure.message}", failure)
            }
        }
    }

    /** Step -1 is the start of the procedure. In each range, the crash follows the step with that number. */
    private fun crashDuringReplacement(cluster: SimulatedCluster, victim: Victim, stepNumber: Int, delay: Long) {
        val keys = cluster.splitAndFill()
        val dead = cluster.loseLeader()
        cluster.join("n4")
        val writer = Writer(cluster)
        var crashCount = 0
        val crash = { rangeId: Long ->
            cluster.loop.after(delay) {
                val ids = victimsOf(cluster, victim, rangeId)
                ids.forEach(cluster::crash)
                crashCount += ids.size
                cluster.loop.after(700) { ids.forEach(cluster::start) }
            }
        }
        val replacement = SimulatedReplacement(cluster, dead, "n4")
        replacement.afterStep = { rangeId, _ -> if (replacement.stepsIn(rangeId).size == stepNumber + 1) crash(rangeId) }
        if (stepNumber < 0) crash(cluster.ranges.single().id)
        replacement.start()

        cluster.finish(replacement)
        cluster.loop.runFor(2_000)
        writer.stop()
        cluster.loop.runFor(10_000)
        assertTrue(crashCount > 0, "nothing crashed")
        assertTrue(writer.acknowledged.size > 10, "only ${writer.acknowledged.size} writes succeeded")
        cluster.requireFullCopies(keys + writer.acknowledged)
    }

    private fun victimsOf(cluster: SimulatedCluster, victim: Victim, rangeId: Long): List<String> {
        // During an election nobody leads, and the crash hits one that may win it.
        val leader = cluster.lastLeadOf(rangeId)?.first?.takeIf { cluster.node(it) != null } ?: cluster.nodeIds.first { it != "n4" }
        val ids = when (victim) {
            Victim.LEADER -> listOf(leader)
            Victim.FOLLOWER -> cluster.nodeIds.filter { it != leader && it != "n4" }
            Victim.NEW_NODE -> listOf("n4")
            Victim.ALL -> cluster.nodeIds
        }

        return ids.filter { cluster.node(it) != null }
    }

    /** Writes a new key to one of the ranges four times a second, through any node, and remembers what was acknowledged. */
    private class Writer(private val cluster: SimulatedCluster) {
        val acknowledged = mutableSetOf<Bytes>()
        private var count = 0
        private var isStopped = false

        init {
            writeNext()
        }

        fun stop() {
            isStopped = true
        }

        private fun writeNext(): Unit = cluster.loop.after(250) {
            if (isStopped) return@after

            val nodes = cluster.runningNodes
            if (nodes.isNotEmpty()) {
                val key = Bytes.ofUtf8("${RANGE_PREFIXES[count++ % RANGE_PREFIXES.size]}-$count")
                val write = nodes[cluster.random.nextInt(nodes.size)].store.put(key, key)
                write.whenComplete { result, _ -> if (result == WriteResult.Applied) acknowledged += key }
            }
            writeNext()
        }
    }
}
