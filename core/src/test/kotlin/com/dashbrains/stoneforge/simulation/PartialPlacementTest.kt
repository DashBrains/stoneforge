package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.network.NodeMessage
import com.dashbrains.stoneforge.raft.ReplicaId
import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.KeyRange
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Five nodes keep three copies of each of five ranges, so every node lacks two of them. The nodes n4 and n5 lack the list of nodes. */
class PartialPlacementTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `nodes without the list of nodes read and change it on the others`() = cluster().use { cluster ->
        cluster.awaitRegistration()
        assertEquals(setOf("n1", "n2", "n3"), cluster.runningNodes.filter { it.replicas.cluster != null }.map { it.id }.toSet())

        val outside = cluster.runningNode("n5")
        val new = ClusterNode("n6", cluster.addressOf("n6"), instanceId = 6)
        assertEquals(new, cluster.await(outside.membership.registry.join(new))["n6"])
        assertEquals(new, cluster.await(cluster.runningNode("n4").replicas.readNodes())["n6"])
        cluster.await(outside.membership.registry.remove("n6"))

        assertTrue(cluster.loop.runUntil(5_000) { cluster.runningNodes.all { it.membership.nodes["n6"]?.isRemoved == true } })
        // The keys of the list must not show up for applications, on whichever node.
        for (node in cluster.runningNodes) {
            var start: Bytes? = Bytes.EMPTY
            while (start != null) {
                val page = cluster.await(node.store.scan(Scan(start, end = null, limit = 10)))
                assertEquals(emptyList(), page.entries)
                start = page.nextKey
            }
        }
    }

    @Test
    fun `a range without a majority does not delay the calls to other ranges`() = cluster().use { cluster ->
        // The first range is on n1, n2 and n3, and the third one on n3, n4 and n5.
        val (lostKey, goodKey) = listOf(bytes("a"), bytes("cc"))
        for (key in listOf(lostKey, goodKey)) cluster.store(key)
        cluster.awaitLeader(cluster.ranges[2])
        cluster.loop.runFor(1_000)
        cluster.crash("n1")
        cluster.crash("n2")
        cluster.awaitLeader(cluster.ranges[2])
        cluster.loop.runFor(1_000)

        for (node in cluster.runningNodes) {
            val stuck = List(200) { node.store.put(lostKey, lostKey) } + List(200) { node.store.get(lostKey) }
            val writes = List(20) { node.store.put(goodKey, goodKey) }
            val reads = Consistency.entries.map { node.store.get(goodKey, it) }
            assertTrue(cluster.loop.runUntil(1_000) { (writes + reads).all { it.isDone } }, "${node.id} waits for the lost range")

            assertTrue(writes.all { it.join() == WriteResult.Applied })
            assertTrue(reads.all { it.join() != null })
            assertFalse(stuck.any { it.isDone && !it.isCompletedExceptionally }, "a range without a majority took a strong call")
        }
    }

    @Test
    fun `leaders are spread although each range has other voters`() = cluster(balanceLeaders = true).use { cluster ->
        val counts = { cluster.nodeIds.map { id -> cluster.ranges.count { cluster.lastLeaderOf(it)?.id == id } } }
        assertTrue(cluster.loop.runUntil(30_000) { counts().all { it == 1 } }, "the leaders are not spread: ${counts()}")
        cluster.loop.runFor(5_000)

        val requests = cluster.leadershipRequests.size
        cluster.loop.runFor(30_000)
        assertEquals(requests, cluster.leadershipRequests.size, "balanced nodes went on handing over ranges")
        assertTrue(cluster.leadershipRequests.all { it.isVoter })

        // The four others can still lead at most two ranges each.
        cluster.crash("n3")
        assertTrue(cluster.loop.runUntil(30_000) { counts().sum() == cluster.ranges.size && counts().max() == 2 }, "the leaders are not spread: ${counts()}")
    }

    /** A late report can name a member that was removed since. Its replica stays empty, and nobody may take that for an empty range. */
    @Test
    fun `an outdated report creates a replica that gets no data and answers nothing`() = cluster().use { cluster ->
        val range = cluster.ranges.first()
        val key = bytes("a")
        cluster.store(key)
        cluster.join("n6")
        val new = cluster.runningNode("n6")
        assertTrue(cluster.loop.runUntil(5_000) { new.replicas.locations[range.id] != null })

        val real = checkNotNull(new.replicas.locations[range.id])
        val outdated = real.copy(members = real.members.copy(all = real.members.all + ReplicaId("n6", real.membersIndex + 1)), membersIndex = real.membersIndex + 1)
        new.replicas.receive("n1", NodeMessage.Holdings(incarnation = 1, revision = 1, part = 0, parts = 1, full = true, listOf(outdated), emptySet())) {}
        assertTrue(cluster.loop.runUntil(2_000) { new.held.any { it.range.id == range.id } }, "the report created no replica")

        repeat(2) {
            cluster.loop.runFor(5_000)
            val node = cluster.runningNode("n6")
            val replica = node.held.single()
            assertFalse(replica.canServe)
            assertEquals(null, replica.holding(), "the empty replica takes part in the reports")
            for (consistency in Consistency.entries) assertEquals(bytes("value"), cluster.await(node.store.get(key, consistency)))
            assertEquals(WriteResult.Applied, cluster.await(node.store.put(key, bytes("value"))))
            cluster.crash("n6")
            cluster.start("n6")
        }
        cluster.requireOnlyVotersServe(range)
    }

    private fun SimulatedCluster.requireOnlyVotersServe(range: KeyRange) {
        val servers = runningNodes.filter { node -> node.held.any { it.range.id == range.id && it.canServe } }.map { it.id }

        assertEquals(listOf("n1", "n2", "n3"), servers)
    }

    private fun cluster(balanceLeaders: Boolean = false) = SimulatedCluster(
        seed = 4, directory, nodeCount = 5, splitKeys = listOf("b", "c", "d", "e").map(::bytes), balanceLeaders = balanceLeaders, copies = 3,
    )

    private fun bytes(value: String) = Bytes.ofUtf8(value)
}
