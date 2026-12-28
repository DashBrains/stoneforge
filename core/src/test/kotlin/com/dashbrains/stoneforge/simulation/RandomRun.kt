package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.AutoSplit
import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.KeyGrouping
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.history.Call
import com.dashbrains.stoneforge.history.Request
import com.dashbrains.stoneforge.raft.ReplacementStep
import com.dashbrains.stoneforge.storage.AppliedState
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeList
import java.nio.file.Path

private const val FAULT_PHASE_MILLIS = 60_000L

/** A replacement has to join a node, go through one range more than the clients use, and survive the move of the new node. */
private const val REPLACEMENT_MILLIS = 30_000L
private const val NEW_NODE = "new"

/** What clients saw in one simulated history, and what it left on the nodes. The same seed always gives the same run. */
internal class RandomRun(
    val seed: Long,
    val nodeIds: Set<String>,
    val splitKeys: List<Bytes>,
    private val clientHistory: List<Call>,
    val automaticSplits: List<Call>,
    val finalIndexes: List<Map<KeyRange, Long>>,
    val finalStates: List<List<Entry>>,
    /** The committed members of every range on every node, the one with the list of nodes included. */
    val finalMembers: Map<String, GroupMembers>,
    val finalLists: Set<NodeList>,
    val crashCount: Int,
    val streamBreakCount: Int,
    val dataTransferCount: Int,
    val clusterTransferCount: Int,
    val weakReadCount: Int,
    val missedSplitTransferCount: Int,
    val leadershipTransferCount: Int,
    val replacement: ReplacedNode?,
) {
    val manualSplits = clientHistory.filter { it.request is Request.Split }
    val history = (clientHistory + automaticSplits).sortedBy(Call::start)
    var isLinearizable = false

    /** How the new node took over. [ledRanges] counts the ranges whose last leader it was. The old node [returned] in some runs. */
    class ReplacedNode(val steps: List<Pair<Long, ReplacementStep>>, val wasDoneDuringFaults: Boolean, val ledRanges: Int, val returned: Boolean)

    companion object {
        /**
         * Every fourth seed runs five nodes, where a minority of two can agree on writes that are later
         * overwritten. Every third seed has a single range. The others have a split key between the keys of
         * the clients, and some also have a range that starts between the filler entries and an empty one.
         * In every fifth seed, the clients split no ranges. In every seventh, the ranges split by themselves.
         * In the odd seeds and in every eighth, one node is lost and a new one replaces it. The new node joins with
         * power failures and moves to another address later in half of these runs. The old node comes back with an empty disk in a third of
         * these runs, and with its own disk in another third.
         */
        fun of(seed: Long, directory: Path): RandomRun {
            val splitKeys = when (seed % 3) {
                0L -> emptyList()
                1L -> listOf("b")
                else -> listOf("110", "b", "bb", "c")
            }.map(Bytes::ofUtf8)
            val autoSplit = if (seed % 7 == 2L) AutoSplit(7, KeyGrouping.FixedPrefix(2)) else null
            val nodeCount = if (seed % 4 == 0L) 5 else 3

            return SimulatedCluster(seed, directory, nodeCount, splitKeys, balanceLeaders = true, autoSplit = autoSplit)
                .use { run(seed, splitKeys, it) }
        }

        private fun run(seed: Long, splitKeys: List<Bytes>, cluster: SimulatedCluster): RandomRun {
            val laterSplitKeys = if (seed % 5 == 0L) emptyList() else listOf("110", "a", "aa", "ab", "b", "ba", "bb", "c", "ca", "cb")
            cluster.awaitRegistration()
            val clients = SimulatedClients(cluster, clientCount = 4, laterSplitKeys.map(Bytes::ofUtf8))
            val faults = SimulatedFaults(cluster)
            cluster.messageFaultRate = 0.02
            cluster.streamFaultRate = 0.01
            val replaces = seed % 2 == 1L || seed % 8 == 0L
            val end = cluster.loop.nowMillis + FAULT_PHASE_MILLIS + if (replaces) REPLACEMENT_MILLIS else 0
            val replacement = if (replaces) replaceRandomNode(cluster, end) else null
            cluster.loop.runFor((end - cluster.loop.nowMillis).coerceAtLeast(0))
            val leadershipTransfersDuringFaults = cluster.leadershipTransferCount
            val wasReplacedDuringFaults = replacement?.isDone == true

            faults.stopAndRepair()
            cluster.messageFaultRate = 0.0
            cluster.streamFaultRate = 0.0
            replacement?.let(cluster::finish)
            cluster.loop.runFor(15_000)
            clients.isBestEffortStrong = true
            cluster.loop.runFor(10_000)
            clients.stop()
            cluster.loop.runFor(10_000)
            clients.readEverything()

            val old = replacement?.replacement?.old
            val returned = old?.let(cluster::node)
            check(returned == null || returned.replicas.stopped.isDone) { "$old came back and goes on after its removal" }
            check(cluster.leadershipRequests.all { it.isVoter }) { "a node that does not vote was asked to lead" }
            val nodes = cluster.runningNodes
            return RandomRun(
                seed = seed,
                nodeIds = cluster.nodeIds.toSet(),
                splitKeys = splitKeys,
                clientHistory = clients.history.toList(),
                automaticSplits = cluster.automaticSplits.toList(),
                finalIndexes = nodes.filter { it.isRunning }.map { it.appliedIndexes },
                finalStates = nodes.map(::contentsOf),
                finalMembers = nodes.flatMap { node -> (node.replicas.all + node.replicas.cluster).map { "range ${it.range.label} on ${node.id}" to it.committedMembers } }.toMap(),
                finalLists = nodes.map { it.membership.nodes }.toSet(),
                crashCount = faults.crashCount,
                streamBreakCount = cluster.streamBreakCount,
                dataTransferCount = cluster.dataTransferCount,
                clusterTransferCount = cluster.clusterTransferCount,
                weakReadCount = clients.weakReadCount,
                missedSplitTransferCount = cluster.missedSplitTransferCount,
                leadershipTransferCount = leadershipTransfersDuringFaults,
                replacement = replacement?.let { done ->
                    val ledRanges = nodes.first().replicas.ranges.count { cluster.lastLeadOf(it.id)?.first == NEW_NODE }
                    ReplacedNode(done.steps.toList(), wasReplacedDuringFaults, ledRanges, returned != null)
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

/** Everything on the disk of the node, whichever range it belongs to. */
internal fun contentsOf(node: SimulatedCluster.Node): List<Entry> =
    AppliedState(node.database, KeyRange.ALL).scan(Scan(Bytes.EMPTY, end = null, limit = 1_000)).entries
