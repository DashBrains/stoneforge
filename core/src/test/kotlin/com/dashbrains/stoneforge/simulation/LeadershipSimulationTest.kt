package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Condition
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.storage.KeyRange
import io.microraft.model.message.PreVoteRequest
import io.microraft.model.message.VoteRequest
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LeadershipSimulationTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `spreads leaders and stops moving ranges once they are balanced`() = cluster().use { cluster ->
        val joining = cluster.nodeIds.last()
        cluster.isolate(setOf(joining))
        cluster.awaitBalance(cluster.nodeIds - joining)
        val before = cluster.network.leaders.transferCount
        cluster.heal()

        cluster.awaitBalance(cluster.nodeIds)
        assertTrue(cluster.loop.runUntil(5_000) { cluster.runningNodes.all { node ->
            cluster.ranges.all { range -> node.replicas[range.id].leaderId == cluster.lastLeaderOf(range)?.id }
        } }, "the nodes did not learn the same leaders")
        cluster.awaitBalance(cluster.nodeIds)
        val leaders = cluster.ranges.map { cluster.lastLeaderOf(it)?.id }
        val requests = cluster.leadershipRequests.size
        assertTrue(cluster.network.leaders.transferCount > before, "the previously isolated node received no leaders")

        cluster.loop.runFor(15_000)

        assertEquals(leaders, cluster.ranges.map { cluster.lastLeaderOf(it)?.id })
        assertEquals(requests, cluster.leadershipRequests.size)
    }

    @Test
    fun `a node that lost power gets its share of leaders after it restarts`() = cluster().use { cluster ->
        cluster.awaitBalance(cluster.nodeIds)
        val returning = cluster.nodeIds.last()
        cluster.crash(returning)
        val attemptsBefore = cluster.requestsTo(returning)
        cluster.awaitBalance(cluster.nodeIds - returning)
        cluster.loop.runFor(5_000)
        assertEquals(attemptsBefore, cluster.requestsTo(returning))

        cluster.start(returning)
        cluster.awaitBalance(cluster.nodeIds)

        assertTrue(cluster.requestsTo(returning) > attemptsBefore)
    }

    @Test
    fun `a node cut off before the elections is skipped while the other nodes balance`() = cluster(seed = 6).use { cluster ->
        val isolated = cluster.nodeIds.last()
        cluster.isolate(setOf(isolated))
        val initialFollower = cluster.nodeIds[1]
        // Give one reachable node the first elections. The other can still take over in a transfer.
        cluster.network.dropMessage = { from, _, _, message ->
            val raft = (message as? ReplicaMessage.Raft)?.message
            from == initialFollower && (raft is PreVoteRequest || raft is VoteRequest && raft.isSticky)
        }

        cluster.awaitBalance(cluster.nodeIds - isolated)
        cluster.loop.runFor(10_000)

        assertTrue(cluster.leadershipRequests.isNotEmpty(), "the two reachable nodes never transferred leadership")
        assertEquals(0, cluster.requestsTo(isolated))
        cluster.network.dropMessage = { _, _, _, _ -> false }
        cluster.heal()
        cluster.awaitBalance(cluster.nodeIds)
    }

    @Test
    fun `a returning node leads a range only after it has fetched the data that it missed`() = cluster(lastRange = 'e').use { cluster ->
        val returning = cluster.nodeIds.last()
        cluster.awaitBalance(cluster.nodeIds)
        // A message carries one key, so this makes fetching slow enough to be asked too early.
        cluster.fillRanges('a'..'e', writeCount = 1, keysPerWrite = 200)
        cluster.isolate(setOf(returning))
        cluster.awaitBalance(cluster.nodeIds - returning)
        // The logs keep fewer entries than this.
        cluster.fillRanges('a'..'e', writeCount = 45, keysPerWrite = 1)
        assertEquals(emptyMap(), cluster.dataTransfers)
        cluster.leadershipRequests.clear()

        cluster.heal()
        cluster.awaitBalance(cluster.nodeIds)

        val requests = cluster.leadershipRequests.filter { it.target == returning }
        assertTrue(requests.isNotEmpty())
        assertEquals(emptyList(), requests.filter { !it.hasFetchedData }.map { it.rangeId })
    }

    @Test
    fun `writes through every node succeed once while their ranges move`() = cluster(lastRange = 'f').use { cluster ->
        val returning = cluster.nodeIds.last()
        cluster.isolate(setOf(returning))
        cluster.awaitBalance(cluster.nodeIds - returning)
        cluster.heal()
        val transfersBefore = cluster.network.leaders.transferCount
        val end = cluster.loop.nowMillis + 8_000
        val answers = mutableListOf<CompletableFuture<WriteResult>>()
        var longestWaitMillis = 0L

        // Each write expects the value of the one before, so a write that is applied twice would fail.
        fun writeNext(node: SimulatedNode, key: Bytes, number: Int) {
            if (cluster.loop.nowMillis > end) return
            val start = cluster.loop.nowMillis
            val previous = if (number == 0) null else Bytes.ofUtf8("${number - 1}")
            val answer = node.store.write(Write(listOf(Mutation.Put(key, Bytes.ofUtf8("$number"))), listOf(Condition(key, previous))))
            answers += answer
            answer.whenComplete { _, _ ->
                // The first write can wait until the node that was cut off has heard from the leader.
                if (number > 0) longestWaitMillis = maxOf(longestWaitMillis, cluster.loop.nowMillis - start)
                cluster.loop.after(1) { writeNext(node, key, number + 1) }
            }
        }
        for (node in cluster.runningNodes) for (range in 'a'..'f') writeNext(node, Bytes.ofUtf8("$range-${node.id}"), number = 0)
        cluster.loop.runFor(8_000)
        val transfersUnderLoad = cluster.network.leaders.transferCount - transfersBefore
        answers.toList().forEach { cluster.await(it) }

        assertTrue(transfersUnderLoad > 0, "no range moved")
        assertEquals(setOf<WriteResult>(WriteResult.Applied), answers.map { it.join() }.toSet())
        // A leader asks again only after a second. A transfer under load must not have to wait for that.
        assertTrue(longestWaitMillis < 500, "a write waited for $longestWaitMillis ms")
        cluster.awaitBalance(cluster.nodeIds)
    }

    /** The first two ranges already have the new node instead of the lost one. In the third, it only learns. */
    @Test
    fun `a new node leads only the ranges in which it votes`() = cluster(lastRange = 'f').use { cluster ->
        cluster.awaitBalance(cluster.nodeIds)
        val lost = cluster.nodeIds.first()
        cluster.lose(lost)
        cluster.join("n4")
        val replacement = SimulatedReplacement(cluster, lost, "n4")
        val replaced = cluster.ranges.take(2).map { it.id }.toSet()
        replacement.afterStep = { rangeId, _ -> replacement.isPaused = rangeId !in replaced + KeyRange.CLUSTER.id }
        replacement.start()
        assertTrue(cluster.loop.runUntil(60_000) { replacement.isPaused }, "stopped after ${replacement.steps}")

        cluster.loop.runFor(20_000)

        val leaders = cluster.ranges.associate { it.id to checkNotNull(cluster.lastLeaderOf(it)) { "range ${it.label} has no leader" }.id }
        val counts = cluster.runningNodes.associate { node -> node.id to leaders.values.count { it == node.id } }
        val ledByNewNode = leaders.filterValues { it == "n4" }.keys
        assertTrue(ledByNewNode.isNotEmpty() && replaced.containsAll(ledByNewNode), "the new node leads $ledByNewNode and votes in $replaced")
        for ((rangeId, leader) in leaders) {
            val otherVoters = if (rangeId in replaced) counts - leader else counts - leader - "n4"
            assertTrue(otherVoters.values.all { counts.getValue(leader) - it <= 1 }, "$leader could still hand over range $rangeId: $counts")
        }
        assertTrue(cluster.leadershipRequests.all { it.isVoter }, "a node that does not vote was asked to lead")
        assertEquals(0, cluster.leadershipRequests.count { it.target == lost && it.rangeId in replaced })

        replacement.afterStep = { _, _ -> }
        replacement.isPaused = false
        cluster.finish(replacement)
        cluster.awaitBalance(cluster.nodeIds)
    }

    private fun cluster(lastRange: Char = 's', seed: Long = 5) = SimulatedCluster(
        seed,
        directory = directory,
        splitKeys = ('b'..lastRange).map { Bytes.ofUtf8(it.toString()) },
        balanceLeaders = true,
    )

    private fun SimulatedCluster.fillRanges(ranges: CharRange, writeCount: Int, keysPerWrite: Int) {
        val store = runningNodes.first().store
        repeat(writeCount) { write ->
            ranges.map { range ->
                store.write(Write((0 until keysPerWrite).map { Mutation.Put(Bytes.ofUtf8("$range$write-$it"), Bytes.EMPTY) }))
            }.forEach { assertEquals(WriteResult.Applied, await(it)) }
        }
    }

    private fun SimulatedCluster.requestsTo(id: String): Int = leadershipRequests.count { it.target == id }

    private fun SimulatedCluster.awaitBalance(members: List<String>) {
        fun leads(): Map<String?, Int> = ranges.groupingBy { lastLeaderOf(it)?.id }.eachCount()

        val balanced = loop.runUntil(30_000) {
            val counts = leads()
            val memberCounts = members.map { counts[it] ?: 0 }
            counts.keys.all { it in members } && memberCounts.max() - memberCounts.min() <= 1
        }
        assertTrue(balanced, "leaders did not balance across $members: ${leads()}")
    }
}
