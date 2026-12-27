package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.AutoSplit
import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.KeyGrouping
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.history.Call
import com.dashbrains.stoneforge.history.LinearizabilityChecker
import com.dashbrains.stoneforge.history.Request
import com.dashbrains.stoneforge.raft.delete
import com.dashbrains.stoneforge.raft.put
import com.dashbrains.stoneforge.storage.AppliedState
import com.dashbrains.stoneforge.storage.KeyRange
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val FAULT_PHASE_MILLIS = 60_000L

class ClusterSimulationTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `stays linearizable through power loss, partitions and lost messages`() {
        val firstSeed = System.getProperty("stoneforge.simulation.firstSeed")?.toLong() ?: 1
        val seedCount = System.getProperty("stoneforge.simulation.seeds")?.toLong() ?: 20

        // Each seed is a separate single-threaded simulation, so seeds can share the machine's cores.
        val runs = (firstSeed until firstSeed + seedCount).toList().parallelStream().map { seed ->
            try {
                runWithFaults(seed).also { it.isLinearizable = LinearizabilityChecker(it.splitKeys).isLinearizable(it.history) }
            } catch (failure: Throwable) {
                throw AssertionError("seed $seed failed: ${failure.message}", failure)
            }
        }.toList()

        for (run in runs) {
            assertTrue(run.isLinearizable, "seed ${run.seed} is not linearizable:\n${run.history.joinToString("\n")}")
            assertEquals(run.nodeCount, run.finalIndexes.size, "seed ${run.seed}: a node stopped by itself")
            assertEquals(1, run.finalIndexes.toSet().size, "seed ${run.seed}: replicas did not catch up: ${run.finalIndexes}")
            assertEquals(1, run.finalStates.toSet().size, "seed ${run.seed}: replicas hold different data")
        }

        val acknowledged = runs.sumOf { run -> run.history.count { it.end != null } }
        val unknown = runs.sumOf { run -> run.history.count { it.end == null } }
        val crashes = runs.sumOf { it.crashCount }
        val transfers = runs.sumOf { it.dataTransferCount }
        val leadershipTransfers = runs.sumOf { it.leadershipTransferCount }
        val weakReads = runs.sumOf { it.weakReadCount }
        val splits = runs.sumOf { it.finalIndexes.first().size - 1 - it.splitKeys.size }
        val repeatedSplits = runs.sumOf { run ->
            val acknowledged = run.manualSplits.filter { it.end != null }.map { (it.request as Request.Split).key }
            acknowledged.size - (acknowledged.toSet() - run.splitKeys.toSet()).size
        }
        val automaticSplits = runs.sumOf { run -> run.automaticSplits.count { it.end != null } }
        val missedSplits = runs.sumOf { it.missedSplitTransferCount }
        println("simulated $seedCount seeds: $acknowledged acknowledged calls, $unknown unknown outcomes, $weakReads weak reads, $crashes crashes, $transfers data transfers, $splits splits ($automaticSplits acknowledged automatic proposals), $repeatedSplits repeated splits, $missedSplits transfers after a missed split, $leadershipTransfers leadership transfers during faults")
        assertTrue(acknowledged > seedCount * 50, "too few calls succeeded to prove anything: $acknowledged")
        assertTrue(weakReads > seedCount * 10, "too few weak reads succeeded to prove anything: $weakReads")
        assertTrue(crashes > seedCount, "too few crashes to prove anything: $crashes")
        assertTrue(transfers >= seedCount, "too few data transfers to prove anything: $transfers")
        // A few seeds can lack these. One in five has no manual splits.
        if (seedCount >= 20) {
            assertTrue(leadershipTransfers >= seedCount, "too few leadership transfers during faults to prove anything: $leadershipTransfers")
            assertTrue(automaticSplits * 10 >= seedCount, "too few automatic splits to prove anything: $automaticSplits")
            assertTrue(splits - automaticSplits >= seedCount, "too few splits by clients to prove anything: $splits")
            assertTrue(repeatedSplits >= seedCount, "too few splits at a key where a range starts already: $repeatedSplits")
            assertTrue(missedSplits * 5 >= seedCount, "too few nodes fetched the data of a range that was split meanwhile: $missedSplits")
        }
    }

    @Test
    fun `replays a seed exactly`() {
        val (first, second) = listOf(16L, 16L).parallelStream().map(::runWithFaults).toList()

        assertTrue(first.automaticSplits.any { it.end != null }, "no range split by itself, so take another seed")
        assertEquals(first.history.map(Call::toString), second.history.map(Call::toString))
        assertEquals(first.finalStates, second.finalStates)
    }

    @Test
    fun `keeps every acknowledged write when all nodes lose power together`() {
        newCluster(seed = 1).use { cluster ->
            val expected = (1..50).map { Entry(Bytes.ofUtf8("key%02d".format(it)), Bytes.ofUtf8("value$it")) }
            expected.forEach { (key, value) ->
                val leader = cluster.awaitLeader()
                assertEquals(WriteResult.Applied, cluster.await(leader.replica.put(key, value)))
            }

            cluster.nodeIds.forEach(cluster::crash)
            cluster.nodeIds.forEach(cluster::start)

            val leader = cluster.awaitLeader()
            val page = cluster.await(leader.replica.scan(Scan(Bytes.EMPTY, end = null, limit = 100)))
            assertEquals(expected, page.entries)
        }
    }

    @Test
    fun `a node that cannot apply an entry stops and the others carry on`() {
        newCluster(seed = 1).use { cluster ->
            val follower = cluster.awaitLeader().let { leader -> cluster.runningNodes.first { it != leader } }

            // Applying an entry records its index in the metadata, so every later apply on this node fails.
            follower.database.rocks.dropColumnFamily(follower.database.metadata)
            val key = Bytes.ofUtf8("key")
            repeat(3) { cluster.await(cluster.awaitLeader().replica.put(key, Bytes.ofUtf8("value$it"))) }

            assertTrue(cluster.loop.runUntil(10_000) { !follower.replica.isRunning }, "the broken node kept running")
            assertEquals(Bytes.ofUtf8("value2"), cluster.await(cluster.awaitLeader().replica.get(key)))
        }
    }

    @Test
    fun `a caller that changes its list later does not change the write`() {
        newCluster(seed = 1).use { cluster ->
            val leader = cluster.awaitLeader()
            val follower = cluster.runningNodes.first { it != leader }
            val key = Bytes.ofUtf8("key")
            val written = Bytes.ofUtf8("written")
            val mutations = mutableListOf<Mutation>(Mutation.Put(key, written))

            cluster.isolate(setOf(follower.id))
            assertEquals(WriteResult.Applied, cluster.await(leader.store.write(Write(mutations))))
            mutations[0] = Mutation.Put(key, Bytes.ofUtf8("changed later"))
            cluster.heal()

            val applied = { follower.replica.appliedIndex >= leader.replica.appliedIndex }
            assertTrue(cluster.loop.runUntil(10_000, applied), "the follower did not catch up")
            assertEquals(listOf(Entry(key, written)), contents(follower))
        }
    }

    @Test
    fun `a node that fell far behind fetches the data and keeps it through a crash`() {
        newCluster(seed = 1).use { cluster ->
            val behind = cluster.awaitLeader().let { leader -> cluster.runningNodes.first { it != leader } }.id
            val key = Bytes.ofUtf8("key")
            cluster.await(cluster.awaitLeader().replica.put(Bytes.ofUtf8("deleted"), key))
            cluster.loop.runFor(1_000)

            cluster.isolate(setOf(behind))
            cluster.await(cluster.awaitLeader().replica.delete(Bytes.ofUtf8("deleted")))
            repeat(60) { cluster.await(cluster.awaitLeader().replica.put(key, Bytes.ofUtf8("value$it"))) }
            assertEquals(0, cluster.dataTransferCount)

            cluster.heal()
            cluster.awaitSameIndexAsLeader(behind)
            assertTrue(cluster.dataTransferCount > 0, "the node caught up without a transfer")
            assertEquals(listOf(Entry(key, Bytes.ofUtf8("value59"))), contents(checkNotNull(cluster.node(behind))))

            cluster.crash(behind)
            cluster.start(behind)
            cluster.awaitSameIndexAsLeader(behind)
            assertEquals(listOf(Entry(key, Bytes.ofUtf8("value59"))), contents(checkNotNull(cluster.node(behind))))
        }
    }

    @Test
    fun `a node that is fetching data starts over when the sender crashes`() {
        newCluster(seed = 1).use { cluster ->
            val behind = cluster.awaitLeader().let { leader -> cluster.runningNodes.first { it != leader } }.id
            cluster.isolate(setOf(behind))
            repeat(60) { cluster.await(cluster.awaitLeader().replica.put(Bytes.ofUtf8("key$it"), Bytes.ofUtf8("value"))) }

            // Every part holds one entry, so the transfer is still running when its first part arrives.
            val sender = cluster.awaitLeader().id
            cluster.heal()
            val receivedDirectory = checkNotNull(cluster.node(behind)).database.receivedDirectory
            assertTrue(cluster.loop.runUntil(10_000) { receivedDirectory.listDirectoryEntries().isNotEmpty() }, "no transfer started")
            assertEquals(0, cluster.dataTransferCount)
            cluster.crash(sender)

            cluster.awaitSameIndexAsLeader(behind)
            assertEquals(60, contents(checkNotNull(cluster.node(behind))).size)
        }
    }

    private fun SimulatedCluster.awaitSameIndexAsLeader(id: String) {
        val target = awaitLeader().replica.appliedIndex
        assertTrue(loop.runUntil(30_000) { checkNotNull(node(id)).replica.appliedIndex >= target }, "$id did not catch up")
    }

    private class Run(
        val seed: Long,
        val nodeCount: Int,
        val splitKeys: List<Bytes>,
        private val clientHistory: List<Call>,
        val automaticSplits: List<Call>,
        val finalIndexes: List<Map<KeyRange, Long>>,
        val finalStates: List<List<Entry>>,
        val crashCount: Int,
        val dataTransferCount: Int,
        val weakReadCount: Int,
        val missedSplitTransferCount: Int,
        val leadershipTransferCount: Int,
    ) {
        val manualSplits = clientHistory.filter { it.request is Request.Split }
        val history = (clientHistory + automaticSplits).sortedBy(Call::start)
        var isLinearizable = false
    }

    /**
     * Every fourth seed runs five nodes, where a minority of two can agree on writes that are later
     * overwritten. Every third seed has a single range. The others have a split key between the keys of
     * the clients, and some also have a range that starts between the filler entries and an empty one.
     * In every fifth seed, the clients split no ranges. In every seventh, the ranges split by themselves.
     */
    private fun runWithFaults(seed: Long): Run {
        val splitKeys = when (seed % 3) {
            0L -> emptyList()
            1L -> listOf("b")
            else -> listOf("110", "b", "bb", "c")
        }.map(Bytes::ofUtf8)

        val autoSplit = if (seed % 7 == 2L) AutoSplit(7, KeyGrouping.FixedPrefix(2)) else null

        return newCluster(seed, nodeCount = if (seed % 4 == 0L) 5 else 3, splitKeys, balanceLeaders = true, autoSplit).use { cluster ->
            runWithFaults(seed, splitKeys, cluster)
        }
    }

    private fun runWithFaults(seed: Long, splitKeys: List<Bytes>, cluster: SimulatedCluster): Run {
        val laterSplitKeys = if (seed % 5 == 0L) emptyList() else listOf("110", "a", "aa", "ab", "b", "ba", "bb", "c", "ca", "cb")
        val clients = SimulatedClients(cluster, clientCount = 4, laterSplitKeys.map(Bytes::ofUtf8))
        val faults = SimulatedFaults(cluster)
        cluster.messageFaultRate = 0.02
        cluster.loop.runFor(FAULT_PHASE_MILLIS)
        val leadershipTransfersDuringFaults = cluster.leadershipTransferCount

        faults.stopAndRepair()
        cluster.messageFaultRate = 0.0
        cluster.loop.runFor(15_000)
        clients.isBestEffortStrong = true
        cluster.loop.runFor(10_000)
        clients.stop()
        cluster.loop.runFor(10_000)
        clients.readEverything()

        return Run(
            seed = seed,
            splitKeys = splitKeys,
            nodeCount = cluster.nodeIds.size,
            clientHistory = clients.history.toList(),
            automaticSplits = cluster.automaticSplits.toList(),
            finalIndexes = cluster.runningNodes.filter { it.isRunning }.map { it.appliedIndexes },
            finalStates = cluster.runningNodes.map(::contents),
            crashCount = faults.crashCount,
            dataTransferCount = cluster.dataTransferCount,
            weakReadCount = clients.weakReadCount,
            missedSplitTransferCount = cluster.missedSplitTransferCount,
            leadershipTransferCount = leadershipTransfersDuringFaults,
        )
    }

    /** Everything on the disk of the node, whichever range it belongs to. */
    private fun contents(node: SimulatedCluster.Node): List<Entry> =
        AppliedState(node.database, KeyRange.ALL).scan(Scan(Bytes.EMPTY, end = null, limit = 1_000)).entries

    private fun newCluster(
        seed: Long,
        nodeCount: Int = 3,
        splitKeys: List<Bytes> = emptyList(),
        balanceLeaders: Boolean = false,
        autoSplit: AutoSplit? = null,
    ) = SimulatedCluster(seed, Files.createTempDirectory(directory, "seed$seed-"), nodeCount, splitKeys, balanceLeaders = balanceLeaders, autoSplit = autoSplit)
}
