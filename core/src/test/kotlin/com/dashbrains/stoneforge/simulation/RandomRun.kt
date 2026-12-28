package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.AutoSplit
import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.KeyGrouping
import com.dashbrains.stoneforge.history.Call
import com.dashbrains.stoneforge.history.Request
import com.dashbrains.stoneforge.raft.MembersStep
import com.dashbrains.stoneforge.raft.Move
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeList
import java.nio.file.Path
import java.time.Duration

private const val FAULT_PHASE_MILLIS = 60_000L

/** In runs with a replacement, the return of the old node and the move of the new one have to fall into this time as well. */
private const val REPLACEMENT_MILLIS = 30_000L

/**
 * The faults go on until the replacement is done, but no longer than this. It has to bring up to about ten ranges to
 * the new node one after the other, and most faults interrupt it.
 */
private const val MAX_REPLACEMENT_MILLIS = 300_000L
internal const val NEW_NODE = "new"

/** Short enough that nodes which are only cut off or restart often also count as lost at times. */
private val LOST_AFTER = Duration.ofSeconds(10)
private const val PLANNED_MILLIS = 40_000L

/** The faults go on until the nodes were lost and left, but no longer than this. */
private const val MAX_PLANNED_MILLIS = 180_000L

/** What clients saw in one simulated history, and what it left on the nodes. The same seed always gives the same run. */
internal class RandomRun(
    val seed: Long,
    val founders: Set<String>,
    val nodeIds: Set<String>,
    val splitKeys: List<Bytes>,
    private val clientHistory: List<Call>,
    val automaticSplits: List<Call>,
    /** Whether a node stopped by itself. */
    val hasStoppedNode: Boolean,
    val finalStates: List<List<Entry>>,
    val finalLists: Set<NodeList>,
    val crashCount: Int,
    val streamBreakCount: Int,
    val dataTransferCount: Int,
    val clusterTransferCount: Int,
    val weakReadCount: Int,
    val remoteWeakReadCountWhileHealthy: Int,
    val missedSplitTransferCount: Int,
    val leadershipTransferCount: Int,
    val replacement: ReplacedNode?,
    /** The finished moves with their ranges, or `null` if the nodes of the ranges change only by a replacement. */
    val moves: List<Pair<Long, Move>>?,
    val movesDuringFaults: Int,
    /** What the cluster did by itself, or `null` if nothing planned changes. */
    val planned: PlannedByCluster?,
    val finalReplicas: Map<KeyRange, List<FinalReplica>>,
    val traffic: RangeTraffic,
) {
    val manualSplits = clientHistory.filter { it.request is Request.Split }
    val history = (clientHistory + automaticSplits).sortedBy(Call::start)
    var isLinearizable = false

    /** How the new node took over from the [old] one. [ledRanges] counts the ranges whose last leader it was. The old node [returned] in some runs. */
    class ReplacedNode(
        val old: String,
        val steps: List<Pair<Long, MembersStep>>,
        val wasDoneDuringFaults: Boolean,
        val ledRanges: Int,
        val returned: Boolean,
    )

    /** The [done] changes, some of them [duringFaults]. The ranges should end on the nodes [on], whose loads are even. The [lost] node is still in the list. */
    class PlannedByCluster(val done: List<ChangeOfPlanner>, val duringFaults: Int, val hosts: Int, val lost: String, val leaving: String, val on: Set<String>) {
        val fingerprint: List<String> = done.map { "${it.startMillis} ${it.host} ${it.rangeId} ${it.plan}" }
    }

    companion object {
        /**
         * Every fourth seed runs five nodes, where a minority of two can agree on writes that are later
         * overwritten. Every third seed has a single range. The others have a split key between the keys of
         * the clients, and some also have a range that starts between the filler entries and an empty one.
         * In every fifth seed, the clients split no ranges. In every seventh, the ranges split by themselves.
         * In the odd seeds and in every eighth, one node is lost and a new one replaces it. The new node joins with
         * power failures and moves to another address later in half of these runs. The old node comes back with an empty disk in a third of
         * these runs, and with its own disk in another third.
         *
         * With fewer copies than nodes, random ranges move in all other runs. In every fourth of the seeds, the cluster plans its
         * changes itself instead, while a node joins, one is lost for good and one is removed.
         */
        fun of(seed: Long, directory: Path, partialPlacement: Boolean = false): RandomRun {
            val splitKeys = when (if (partialPlacement) 2L else seed % 3) {
                0L -> emptyList()
                1L -> listOf("b")
                else -> listOf("110", "b", "bb", "c")
            }.map(Bytes::ofUtf8)
            val autoSplit = if (seed % 7 == 2L) AutoSplit(7, KeyGrouping.FixedPrefix(2)) else null
            val nodeCount = if (partialPlacement || seed % 4 == 0L) 5 else 3

            return SimulatedCluster(
                seed, directory, nodeCount, splitKeys,
                balanceLeaders = true, autoSplit = autoSplit, copies = if (partialPlacement) 3 else nodeCount,
                replaceLostNodesAfter = LOST_AFTER.takeIf { partialPlacement && seed % 4 == 0L },
            )
                .use { run(seed, splitKeys, it, isPlanned = partialPlacement && seed % 4 == 0L) }
        }

        private fun run(seed: Long, splitKeys: List<Bytes>, cluster: SimulatedCluster, isPlanned: Boolean): RandomRun {
            val laterSplitKeys = if (seed % 5 == 0L) emptyList() else listOf("110", "a", "aa", "ab", "b", "ba", "bb", "c", "ca", "cb")
            cluster.awaitRegistration()
            val clients = SimulatedClients(cluster, clientCount = 4, laterSplitKeys.map(Bytes::ofUtf8))
            val faults = SimulatedFaults(cluster)
            cluster.messageFaultRate = 0.02
            cluster.streamFaultRate = 0.01
            val replaces = !isPlanned && (seed % 2 == 1L || seed % 8 == 0L)
            val end = cluster.loop.nowMillis + FAULT_PHASE_MILLIS + if (replaces) REPLACEMENT_MILLIS else if (isPlanned) PLANNED_MILLIS else 0
            val planned = if (isPlanned) PlannedNodes(cluster) else null
            val replacement = if (replaces) replaceRandomNode(cluster, end) else null
            // With as many copies as nodes, a range has nowhere to go.
            val moves = if (!replaces && !isPlanned && cluster.copies < cluster.nodeIds.size) SimulatedMoves(cluster) else null
            cluster.loop.runFor((end - cluster.loop.nowMillis).coerceAtLeast(0))
            replacement?.let { cluster.loop.runUntil(MAX_REPLACEMENT_MILLIS) { it.isDone } }
            val leadershipTransfersDuringFaults = cluster.network.leaders.transferCount
            val wasReplacedDuringFaults = replacement?.isDone == true
            val movesDuringFaults = moves?.done?.size ?: 0
            planned?.let {
                val isDone = cluster.loop.runUntil(MAX_PLANNED_MILLIS) { it.hasLeft && it.lost !in cluster.nodeIds }
                check(isDone) { "no moment came to lose ${it.lost}, or ${it.leaving} could not leave" }
            }
            val plannedDuringFaults = cluster.upkeep.plannedChanges.count { it.isDone }

            faults.stopAndRepair()
            cluster.messageFaultRate = 0.0
            cluster.streamFaultRate = 0.0
            replacement?.let(cluster::finish)
            planned?.let { check(cluster.loop.runUntil(MAX_PLANNED_MILLIS) { it.isRemoved }) { "${it.leaving} was not removed" } }
            moves?.let {
                it.stop()
                check(cluster.loop.runUntil(120_000) { it.isSettled }) { "the ranges did not settle after ${it.done}" }
            }
            cluster.loop.runFor(15_000)
            clients.isClusterHealthy = true
            cluster.loop.runFor(10_000)
            clients.stop()
            cluster.loop.runFor(10_000)
            clients.readEverything()
            planned?.let { cluster.awaitSpread(it.remaining) }

            val old = replacement?.replacement?.old ?: planned?.leaving
            val returned = old?.let(cluster::node)
            check(returned == null || returned.replicas.stopped.isDone) { "$old came back and goes on after its removal" }
            check(cluster.leadershipRequests.all { it.isVoter }) { "a node that does not vote was asked to lead" }
            val nodes = cluster.runningNodes
            return RandomRun(
                seed = seed,
                founders = cluster.founders.toSet(),
                nodeIds = cluster.nodeIds.toSet(),
                splitKeys = splitKeys,
                clientHistory = clients.history.toList(),
                automaticSplits = cluster.upkeep.automaticSplits.toList(),
                hasStoppedNode = nodes.any { !it.isRunning },
                finalStates = nodes.map(::contentsOf),
                finalLists = nodes.map { it.membership.nodes }.toSet(),
                crashCount = faults.crashCount,
                streamBreakCount = cluster.network.streamBreakCount,
                dataTransferCount = cluster.dataTransferCount,
                clusterTransferCount = cluster.network.clusterTransferCount,
                weakReadCount = clients.weakReadCount,
                remoteWeakReadCountWhileHealthy = clients.remoteWeakReadCountWhileHealthy,
                missedSplitTransferCount = cluster.network.missedSplitTransferCount,
                leadershipTransferCount = leadershipTransfersDuringFaults,
                finalReplicas = cluster.finalReplicas(),
                traffic = cluster.traffic,
                moves = moves?.done?.toList(),
                movesDuringFaults = movesDuringFaults,
                planned = planned?.let { nodes ->
                    val done = cluster.upkeep.plannedChanges.filter { it.isDone }
                    PlannedByCluster(done, plannedDuringFaults, done.map { it.host }.toSet().size, nodes.lost, nodes.leaving, nodes.remaining)
                },
                replacement = replacement?.let { done ->
                    val ledRanges = nodes.first { it.id == NEW_NODE }.replicas.ranges.count { cluster.lastLeadOf(it.id)?.first == NEW_NODE }
                    ReplacedNode(done.old, done.steps.toList(), wasReplacedDuringFaults, ledRanges, returned != null)
                },
            )
        }

        /** The faults go on until [end]. They can hit the other nodes and the new one at any step. */
        private fun replaceRandomNode(cluster: SimulatedCluster, end: Long): SimulatedReplacement {
            cluster.loop.runFor(5_000 + cluster.random.nextLong(15_000))
            val lost = cluster.nodeIds[cluster.random.nextInt(cluster.nodeIds.size)]
            val fate = cluster.random.nextInt(3)
            if (fate == 0) cluster.retire(lost) else cluster.lose(lost)
            if (fate < 2) cluster.loop.after(cluster.random.nextLong(40_000)) { cluster.startOutside(lost) }
            cluster.loop.runFor(1_000)
            cluster.join(NEW_NODE, powerFails = true)
            if (cluster.random.nextBoolean()) cluster.loop.after(cluster.random.nextLong(40_000)) { if (cluster.loop.nowMillis < end) moveNewNode(cluster) }

            return cluster.replace(lost, NEW_NODE)
        }

        private fun moveNewNode(cluster: SimulatedCluster) {
            cluster.crash(NEW_NODE)
            cluster.move(NEW_NODE)
            // The faults can have crashed it already and start it again themselves.
            cluster.loop.after(1_000) { if (cluster.node(NEW_NODE) == null) cluster.start(NEW_NODE) }
        }
    }
}
