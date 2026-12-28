package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.KeyRange
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Every node has to learn who belongs to the cluster, on whichever way the news reaches it, and has to know it after a restart. */
class NodeListSimulationTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `every founder registers through power loss, partitions and lost messages`() = (1L..12).toList().parallelStream().forEach { seed ->
        withCluster(seed, nodeCount = if (seed % 3 == 0L) 5 else 3) { cluster ->
            val faults = SimulatedFaults(cluster)
            cluster.messageFaultRate = 0.05
            cluster.streamFaultRate = 0.02
            cluster.loop.runFor(20_000)

            faults.stopAndRepair()
            cluster.messageFaultRate = 0.0
            cluster.streamFaultRate = 0.0
            cluster.awaitRegistration()
            cluster.requireSameList()
        }
    }

    /** It holds no range, but it belongs to the cluster. */
    @Test
    fun `a node that joined stays healthy without any range`() = withCluster { cluster ->
        cluster.store(bytes("a"))
        cluster.join("n4")

        repeat(2) {
            cluster.loop.runFor(60_000)
            val new = checkNotNull(cluster.node("n4"))
            assertTrue(new.isRunning, "the new node stopped")
            for (consistency in listOf(Consistency.EVENTUAL, Consistency.STRONG)) {
                val read = new.store.get(bytes("a"), consistency)
                assertTrue(cluster.loop.runUntil(10_000, read::isDone))
                assertIs<StoreException.Unavailable>(read.handle { _, failure -> failure }.join())
            }
            cluster.requireSameList()
            cluster.restartAll()
        }
    }

    /** In both cases the node has to go on as the instance that the list may name already. */
    @Test
    fun `the power can fail before and after a member stores the new node`() = withCluster { cluster ->
        val join = SimulatedJoin(cluster, "n4")
        val fail = { throw SimulatedJoin.PowerFailure() }

        join.onRequest = fail
        assertFalse(join.attempt())
        cluster.loop.runFor(2_000)
        assertTrue(cluster.runningNodes.all { it.membership.nodes["n4"] == null })

        join.onRequest = {}
        join.onAnswer = fail
        assertFalse(join.attempt())
        cluster.loop.runFor(2_000)
        val registered = cluster.runningNodes.map { it.membership.nodes["n4"] }.toSet().single()

        join.onAnswer = {}
        join.run()
        cluster.join("n4")
        assertEquals(registered, checkNotNull(cluster.node("n4")).membership.nodes["n4"])
        cluster.requireSameList()
    }

    @Test
    fun `a second node cannot join with an ID that another one has or had`() = withCluster { cluster ->
        cluster.join("n4")
        cluster.lose("n4")

        assertContains(assertFailsWith<Exception> { cluster.join("n4") }.message.orEmpty(), "another data directory")
        cluster.awaitCall { it.membership.registry.remove("n4") }
        assertContains(assertFailsWith<Exception> { cluster.join("n4") }.message.orEmpty(), "was removed")
    }

    /** The absent node gets the list from the others at once, and later the data that is older or newer than that. */
    @Test
    fun `the list comes with a push and with the data of the cluster range`() = withCluster { cluster ->
        cluster.awaitRegistration()
        val absent = cluster.nodeIds.first { it != cluster.lastLeadOf(KeyRange.CLUSTER.id)?.first }
        cluster.isolate(setOf(absent))
        val members = { cluster.runningNodes.filter { it.id != absent } }
        repeat(50) { number ->
            val spare = ClusterNode("spare$number", cluster.addressOf("spare$number"), instanceId = 1L + number)
            cluster.await(members()[number % 2].membership.registry.join(spare))
        }

        cluster.heal()
        assertTrue(cluster.loop.runUntil(20_000) { cluster.clusterTransferCount > 0 }, "the absent node caught up from the log")
        cluster.requireSameList()
        cluster.restartAll()
        cluster.requireSameList()
        assertEquals(53, cluster.runningNodes.first().membership.nodes.activeIds.size)
    }

    @Test
    fun `without a majority for the list, applications go on and only joins and removals wait`() = withCluster { cluster ->
        cluster.awaitRegistration()
        cluster.silentRanges = setOf(KeyRange.CLUSTER.id)
        cluster.loop.runFor(10_000)

        cluster.store(bytes("a"))
        assertEquals(bytes("value"), cluster.awaitCall { it.store.get(bytes("a")) })
        val member = cluster.runningNodes.first()
        val removal = member.membership.registry.remove("n3")
        assertTrue(cluster.loop.runUntil(20_000, removal::isDone))
        assertTrue(removal.isCompletedExceptionally, "one node changed the list alone")
        assertTrue(cluster.runningNodes.all { it.isRunning })

        cluster.silentRanges = emptySet()
        cluster.join("n4")
        cluster.requireSameList()
    }

    /** Two moves in a row can leave a late request with the first address behind. */
    @Test
    fun `a node that joined later can move, also while it votes`() = withCluster { cluster ->
        val keys = cluster.splitAndFill()
        val dead = cluster.loseLeader()
        cluster.join("n4")
        cluster.finish(cluster.replace(dead, "n4"))

        for (pause in listOf(1_500L, 0L, 10_000L)) {
            cluster.crash("n4")
            cluster.move("n4")
            cluster.start("n4")
            cluster.loop.runFor(pause)
        }

        cluster.loop.runFor(20_000)
        for (node in cluster.runningNodes) assertEquals(cluster.addressOf("n4"), node.membership.nodes["n4"]?.address, "on ${node.id}")
        cluster.requireFullCopies(keys)
        cluster.crash(cluster.runningNodes.first { it.id != "n4" }.id)
        for (key in keys) cluster.store(key)
    }

    /** It knows only nodes that are gone. The new ones know it from the list and bring the newer list along. */
    @Test
    fun `a node that was away finds a cluster in which all others are new`() = withCluster(nodeCount = 5) { cluster ->
        val keys = cluster.splitAndFill()
        cluster.awaitRegistration()
        val away = cluster.nodeIds.last()
        cluster.crash(away)
        for ((index, old) in (cluster.nodeIds - away).withIndex()) {
            cluster.lose(old)
            cluster.join("n${index + 6}")
            cluster.finish(cluster.replace(old, "n${index + 6}"))
        }

        cluster.start(away)
        val returned = checkNotNull(cluster.node(away))
        assertTrue(returned.membership.nodes.activeIds.none { it in cluster.nodeIds - away }, "it already knew a new node")

        cluster.requireFullCopies(keys)
        cluster.requireSameList()
    }

    private fun SimulatedCluster.restartAll() {
        nodeIds.forEach(::crash)
        nodeIds.forEach(::start)
        for (node in runningNodes) await(node.started)
    }

    private fun SimulatedCluster.requireSameList() {
        val expected = { runningNodes.maxOf { it.membership.nodes.version } }
        assertTrue(
            loop.runUntil(20_000) { runningNodes.all { it.membership.nodes.version == expected() && nodeIds.all(it.membership.nodes.activeIds::contains) } },
            "the nodes have different lists: ${runningNodes.map { it.id to it.membership.nodes }}",
        )

        assertEquals(1, runningNodes.map { it.membership.nodes }.toSet().size)
    }

    private fun withCluster(seed: Long = 1, nodeCount: Int = 3, test: (SimulatedCluster) -> Unit) =
        SimulatedCluster(seed, Files.createTempDirectory(directory, "cluster"), nodeCount).use(test)

    private fun bytes(text: String) = Bytes.ofUtf8(text)
}
