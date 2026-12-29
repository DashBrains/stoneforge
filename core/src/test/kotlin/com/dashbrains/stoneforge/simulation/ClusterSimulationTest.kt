package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.history.Call
import com.dashbrains.stoneforge.history.LinearizabilityChecker
import com.dashbrains.stoneforge.history.Request
import com.dashbrains.stoneforge.raft.Move
import com.dashbrains.stoneforge.raft.Removal
import com.dashbrains.stoneforge.raft.Replacement
import com.dashbrains.stoneforge.raft.delete
import com.dashbrains.stoneforge.raft.put
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.firstRangeMembers
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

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
            requireComplete(run, copies = run.nodeIds.size)
            assertEquals(1, run.finalStates.toSet().size, "seed ${run.seed}: replicas hold different data")
        }

        val acknowledged = runs.sumOf { run -> run.history.count { it.end != null } }
        val unknown = runs.sumOf { run -> run.history.count { it.end == null } }
        val crashes = runs.sumOf { it.crashCount }
        val streamBreaks = runs.sumOf { it.streamBreakCount }
        val transfers = runs.sumOf { it.dataTransferCount }
        val leadershipTransfers = runs.sumOf { it.leadershipTransferCount }
        val weakReads = runs.sumOf { it.weakReadCount }
        val splits = runs.sumOf { it.finalReplicas.size - 2 - it.splitKeys.size }
        val repeatedSplits = runs.sumOf { run ->
            val acknowledged = run.manualSplits.filter { it.end != null }.map { (it.request as Request.Split).key }
            acknowledged.size - (acknowledged.toSet() - run.splitKeys.toSet()).size
        }
        val automaticSplits = runs.sumOf { run -> run.automaticSplits.count { it.end != null } }
        val missedSplits = runs.sumOf { it.missedSplitTransferCount }
        val replacements = runs.mapNotNull { it.replacement }
        val returns = replacements.count { it.returned }
        val clusterTransfers = runs.sumOf { it.clusterTransferCount }
        val replacementsDuringFaults = replacements.count { it.wasDoneDuringFaults }
        val rangesLedByNewNodes = replacements.sumOf { it.ledRanges }
        println("simulated $seedCount seeds: $acknowledged acknowledged calls, $unknown unknown outcomes, $weakReads weak reads, $crashes crashes, $streamBreaks broken streams, $transfers data transfers, $splits splits ($automaticSplits acknowledged automatic proposals), $repeatedSplits repeated splits, $missedSplits transfers after a missed split, $leadershipTransfers leadership transfers during faults, ${replacements.size} replaced nodes ($replacementsDuringFaults of them during faults, $returns came back), $clusterTransfers transfers of the list of nodes, $rangesLedByNewNodes ranges led by a new node at the end")
        assertTrue(acknowledged > seedCount * 50, "too few calls succeeded to prove anything: $acknowledged")
        assertTrue(weakReads > seedCount * 10, "too few weak reads succeeded to prove anything: $weakReads")
        assertTrue(crashes > seedCount, "too few crashes to prove anything: $crashes")
        assertTrue(streamBreaks > seedCount, "too few broken streams to prove anything: $streamBreaks")
        assertTrue(transfers >= seedCount, "too few data transfers to prove anything: $transfers")
        // A few seeds can lack these. One in five has no manual splits.
        if (seedCount >= 20) {
            assertTrue(leadershipTransfers >= seedCount, "too few leadership transfers during faults to prove anything: $leadershipTransfers")
            assertTrue(automaticSplits * 10 >= seedCount, "too few automatic splits to prove anything: $automaticSplits")
            assertTrue(splits - automaticSplits >= seedCount, "too few splits by clients to prove anything: $splits")
            assertTrue(repeatedSplits >= seedCount, "too few splits at a key where a range starts already: $repeatedSplits")
            assertTrue(missedSplits * 5 >= seedCount, "too few nodes fetched the data of a range that was split meanwhile: $missedSplits")
            assertTrue(replacementsDuringFaults * 5 >= seedCount, "too few nodes were replaced during faults to prove anything: $replacementsDuringFaults")
            assertTrue(returns * 5 >= seedCount, "too few replaced nodes came back to prove anything: $returns")
            assertTrue(rangesLedByNewNodes * 5 >= seedCount, "too few ranges have a new node as their leader: $rangesLedByNewNodes")
        }
    }

    @Test
    fun `stays linearizable with three copies spread over five nodes`() {
        val firstSeed = System.getProperty("stoneforge.simulation.firstSeed")?.toLong() ?: 1
        val seedCount = System.getProperty("stoneforge.simulation.seeds")?.toLong() ?: 20
        val results = (firstSeed until firstSeed + seedCount).toList().parallelStream().map { seed ->
            runCatching {
                val run = RandomRun.of(seed, Files.createTempDirectory(directory, "partial$seed-"), partialPlacement = true)
                val checker = LinearizabilityChecker(run.splitKeys)
                assertTrue(checker.isLinearizable(run.history), "seed $seed is not linearizable:\n${run.history.joinToString("\n")}")
                requireComplete(run, copies = 3)
                run
            }.recoverCatching { failure ->
                throw AssertionError("partial placement seed $seed failed: ${failure.message}", failure)
            }
        }.toList()
        val runs = results.map { it.getOrThrow() }

        val reads = runs.sumOf { it.traffic.remoteReads }
        val writes = runs.sumOf { it.traffic.remoteWrites }
        val moved = runs.sumOf { it.traffic.remoteMoved }
        val lost = runs.sumOf { it.traffic.lostReports }
        val refused = runs.sumOf { it.traffic.holderRefusals }
        val transfers = runs.sumOf { it.leadershipTransferCount }
        val splits = runs.sumOf { it.automaticSplits.count { split -> split.end != null } }
        val weakReads = runs.sumOf { it.remoteWeakReadCountWhileHealthy }
        val replacements = runs.mapNotNull { it.replacement }
        val replacementsDuringFaults = replacements.count { it.wasDoneDuringFaults }
        val movedRuns = runs.mapNotNull { it.moves }
        val moves = movedRuns.sumOf { it.size }
        val movesDuringFaults = runs.sumOf { it.movesDuringFaults }
        val comebacks = movedRuns.sumOf { done -> done.withIndex().count { (index, move) -> done.take(index).any { it.first == move.first && it.second.from == move.second.to } } }
        val plannedRuns = runs.mapNotNull { it.planned }
        val planned = plannedRuns.flatMap { it.done }.map { it.plan }
        val plannedMoves = planned.count { it is Move }
        val plannedReplacements = planned.count { it is Replacement }
        val plannedRemovals = planned.count { it is Removal }
        val plannedDuringFaults = plannedRuns.sumOf { it.duringFaults }
        val planningNodes = plannedRuns.sumOf { it.hosts }
        println("planned by the cluster: $plannedMoves moves, $plannedReplacements replacements and $plannedRemovals removals in ${plannedRuns.size} runs ($plannedDuringFaults of them during faults) by $planningNodes nodes")
        println("partial placement: $moves moves in ${movedRuns.size} runs ($movesDuringFaults of them during faults, $comebacks back to a former node), ${replacements.size} replaced nodes ($replacementsDuringFaults of them during faults), $weakReads remote weak reads after the faults, $reads remote read answers, $writes remote write answers, $moved moved answers, $refused missing holders, $lost lost reports, $transfers leadership transfers, $splits automatic splits")
        assertTrue(reads > seedCount, "too few remote reads")
        assertTrue(writes > seedCount, "too few remote writes")
        assertTrue(lost > seedCount, "too few lost holdings reports")
        assertTrue(runs.sumOf { it.crashCount } > seedCount, "too few crashes")
        assertTrue(runs.sumOf { it.streamBreakCount } > seedCount, "too few stream breaks")
        if (seedCount >= 20) {
            assertTrue(weakReads > seedCount, "too few weak reads were passed on after the faults: $weakReads")
            assertTrue(replacementsDuringFaults * 5 >= seedCount, "too few nodes were replaced during faults to prove anything: $replacementsDuringFaults")
            assertTrue(movesDuringFaults >= seedCount, "too few ranges moved during faults to prove anything: $movesDuringFaults")
            assertTrue(comebacks * 3 >= movedRuns.size * 4, "too few ranges came back to a node to prove anything: $comebacks")
            assertTrue(plannedMoves >= seedCount, "the cluster planned too few moves to prove anything: $plannedMoves")
            assertTrue(plannedReplacements * 2 >= seedCount, "the cluster replaced too few copies to prove anything: $plannedReplacements")
            assertTrue(plannedRemovals * 5 >= seedCount, "the cluster removed too few surplus copies to prove anything: $plannedRemovals")
            assertTrue(plannedDuringFaults >= seedCount, "the cluster planned too few changes during faults to prove anything: $plannedDuringFaults")
            assertTrue(planningNodes >= 2 * plannedRuns.size, "too few nodes took over the planning to prove anything: $planningNodes")
            assertTrue(moved > 0, "no remote call learned its key moved")
            assertTrue(transfers > 0, "no leadership transferred during faults")
            assertTrue(splits > 0, "no range split by size")
        }
    }

    /**
     * Every range has to be on the nodes that the placement of the first ranges gives, with the new node in the place of the lost one.
     * After random moves, it can be on any nodes, but on no more than it needs. If the cluster plans the changes itself, no range may be on
     * a node that is lost or leaves. That the loads are even was checked at the end of the run.
     */
    private fun requireComplete(run: RandomRun, copies: Int) {
        assertEquals(false, run.hasStoppedNode, "seed ${run.seed}: a node stopped by itself")
        assertEquals(run.nodeIds + setOfNotNull(run.planned?.lost), run.finalLists.single().activeIds, "seed ${run.seed}: the list has other nodes")
        val ranges = (run.finalReplicas.keys - KeyRange.CLUSTER).sortedBy { it.start }
        assertEquals(listOf<Bytes?>(Bytes.EMPTY) + ranges.map { it.end }, ranges.map { it.start } + null, "seed ${run.seed}: the final ranges have a gap or overlap")

        val first = KeyRange.cutAt(run.splitKeys)
        for ((range, replicas) in run.finalReplicas) {
            val index = if (range.isCluster) 0 else first.indexOfFirst { range.start in it }
            val expected = firstRangeMembers(run.founders, copies, index).map { if (it == run.replacement?.old) NEW_NODE else it }.toSet()
            if (run.planned != null) assertTrue(run.planned.on.containsAll(replicas.map { it.nodeId }), "seed ${run.seed}: holders of ${range.label}")
            else if (run.moves == null) assertEquals(expected, replicas.map { it.nodeId }.toSet(), "seed ${run.seed}: holders of ${range.label}")
            assertTrue(replicas.isComplete(copies), "seed ${run.seed}: ${range.label} is not complete: $replicas")
            assertEquals(1, replicas.map { it.entries }.toSet().size, "seed ${run.seed}: replicas of ${range.label} hold different data")
        }
        val ownData = (run.finalReplicas - KeyRange.CLUSTER).values.flatten().sumOf { it.entries.size }
        assertEquals(ownData, run.finalStates.sumOf { it.size }, "seed ${run.seed}: a node holds data outside its ranges")
    }

    /** Both seeds split ranges by themselves and replace a node, the first one with three nodes and the second one with five. */
    @Test
    fun `replays a seed exactly`() = listOf(9L, 16L).parallelStream().forEach { seed ->
        val (first, second) = listOf(seed, seed).parallelStream().map(::runWithFaults).toList()

        assertTrue(first.automaticSplits.any { it.end != null }, "no range split by itself in seed $seed, so take another one")
        assertEquals(checkNotNull(first.replacement).steps, second.replacement?.steps)
        assertEquals(first.history.map(Call::toString), second.history.map(Call::toString))
        assertEquals(first.finalStates, second.finalStates)
        assertEquals(first.finalReplicas.withoutInstanceIds(), second.finalReplicas.withoutInstanceIds())
    }

    @Test
    fun `replays the changes that the cluster plans exactly`() {
        val (first, second) = listOf(1, 2).parallelStream().map { RandomRun.of(4, Files.createTempDirectory(directory, "planned$it-"), partialPlacement = true) }.toList()

        assertEquals(checkNotNull(first.planned).fingerprint, second.planned?.fingerprint)
        assertEquals(first.history.map(Call::toString), second.history.map(Call::toString))
        assertEquals(first.finalReplicas.withoutInstanceIds(), second.finalReplicas.withoutInstanceIds())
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
    fun `packet loss leaves a sent write pending until the leader loses power`() {
        newCluster(seed = 1).use { cluster ->
            val leader = cluster.awaitLeader()
            val follower = cluster.runningNodes.first { it != leader }
            assertTrue(cluster.loop.runUntil(1_000) { follower.replica.leaderId == leader.id })

            cluster.extraDelayMillis = { from, to -> if (from == follower.id && to == leader.id) null else 0 }
            val write = follower.replica.put(Bytes.ofUtf8("key"), Bytes.ofUtf8("value"))
            cluster.loop.runFor(1_000)
            assertEquals(false, write.isDone)

            cluster.crash(leader.id)
            assertTrue(cluster.loop.runUntil(1_000, write::isDone), "the write kept waiting after the crash")
            assertIs<StoreException.OutcomeUnknown>(write.handle { _, failure -> failure }.join())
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
            assertEquals(listOf(Entry(key, written)), contentsOf(follower))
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
            assertEquals(listOf(Entry(key, Bytes.ofUtf8("value59"))), contentsOf(checkNotNull(cluster.node(behind))))

            cluster.crash(behind)
            cluster.start(behind)
            cluster.awaitSameIndexAsLeader(behind)
            assertEquals(listOf(Entry(key, Bytes.ofUtf8("value59"))), contentsOf(checkNotNull(cluster.node(behind))))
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
            assertEquals(60, contentsOf(checkNotNull(cluster.node(behind))).size)
        }
    }

    private fun SimulatedCluster.awaitSameIndexAsLeader(id: String) {
        val target = awaitLeader().replica.appliedIndex
        assertTrue(loop.runUntil(30_000) { checkNotNull(node(id)).replica.appliedIndex >= target }, "$id did not catch up")
    }

    private fun runWithFaults(seed: Long) = RandomRun.of(seed, Files.createTempDirectory(directory, "seed$seed-"))

    private fun newCluster(seed: Long) = SimulatedCluster(seed, Files.createTempDirectory(directory, "seed$seed-"))
}
