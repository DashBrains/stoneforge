package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.AutoSplit
import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.history.Call
import com.dashbrains.stoneforge.history.Request
import com.dashbrains.stoneforge.planning.NodeContacts
import com.dashbrains.stoneforge.planning.RANGE_OVERHEAD_BYTES
import com.dashbrains.stoneforge.planning.RangePlanner
import com.dashbrains.stoneforge.raft.CallTime
import com.dashbrains.stoneforge.raft.MembersPlan
import com.dashbrains.stoneforge.raft.MembersStep
import com.dashbrains.stoneforge.raft.Replica
import com.dashbrains.stoneforge.range.LeaderBalancer
import com.dashbrains.stoneforge.range.RangeSizes
import com.dashbrains.stoneforge.range.RangeSplitter
import com.dashbrains.stoneforge.range.SplitData
import com.dashbrains.stoneforge.storage.AppliedState
import com.dashbrains.stoneforge.storage.CallMovedException
import com.dashbrains.stoneforge.storage.KeyRange
import java.time.Duration
import java.util.Random
import java.util.concurrent.CompletableFuture
import kotlin.test.assertEquals

/** A change that the node [host] planned at [startMillis]. */
internal class ChangeOfPlanner(val host: String, val startMillis: Long, val rangeId: Long, val plan: MembersPlan, val result: CompletableFuture<MembersStep.Done>) {
    val isDone: Boolean get() = result.isDone && !result.isCompletedExceptionally
}

/** The keys are tiny, so each counts as much as an empty range. RocksDB's own estimate would differ from run to run. */
internal fun simulatedSize(entryCount: Int): Long = entryCount * RANGE_OVERHEAD_BYTES

/** Runs on the nodes what a real node does from time to time. */
internal class SimulatedUpkeep(
    private val cluster: SimulatedCluster,
    private val balanceLeaders: Boolean,
    private val autoSplit: AutoSplit?,
    private val replaceLostNodesAfter: Duration?,
) {

    /** The splits that a node proposed by itself, for the history of all calls. */
    val automaticSplits = mutableListOf<Call>()

    /** Every change that a node has planned, in the order of their starts. */
    val plannedChanges = mutableListOf<ChangeOfPlanner>()

    private val loop = cluster.loop

    fun startOn(node: SimulatedNode) {
        if (balanceLeaders) startBalancer(node)
        autoSplit?.let { startSplitter(node, it) }
        replaceLostNodesAfter?.let { startPlanner(node, it) }
    }

    private fun startPlanner(node: SimulatedNode, lostAfter: Duration) {
        val directory = node.membership.directory
        val sizes = RangeSizes(
            ranges = { node.replicas.activeReplicas().filter(Replica::canServe).map(Replica::range) },
            estimate = { range -> simulatedSize(AppliedState(node.database, range).scan(Scan(range.start, range.end, limit = 1_000)).entries.size) },
            executor = node.executor,
        )
        val planner = RangePlanner(
            nodeId = node.id,
            voterCount = minOf(cluster.copies, cluster.founders.size),
            isLeading = { !node.replicas.isStopping && node.replicas.cluster?.isLeading == true },
            nodes = { node.membership.nodes },
            memberIds = directory::members,
            contacts = NodeContacts({ directory.members() - node.id }, { cluster.network.reachableFrom(node) }, loop.nanoTime),
            locations = node.replicas.locations,
            change = { rangeId, plan -> node.changes.start(rangeId, plan).also { plannedChanges += ChangeOfPlanner(node.id, loop.nowMillis, rangeId, plan, it) } },
            lostAfter = lostAfter,
            executor = node.executor,
            nanoTime = loop.nanoTime,
        )

        node.sizes = sizes
        node.planner = planner
        node.started.thenRun {
            sizes.start()
            planner.start()
        }
    }

    private fun startBalancer(node: SimulatedNode) {
        val balancer = LeaderBalancer(
            nodeId = node.id,
            voterCount = minOf(cluster.copies, cluster.founders.size),
            replicas = node.replicas::activeReplicas,
            locations = node.replicas.locations,
            executor = node.executor,
            clock = loop.clock,
            random = Random(cluster.random.nextLong()),
        )

        node.balancer = balancer
        node.started.thenRun(balancer::start)
    }

    private fun startSplitter(node: SimulatedNode, settings: AutoSplit) {
        // RocksDB's own estimate depends on when it compacts its files, so a seed would not replay exactly.
        val estimate = { range: KeyRange -> AppliedState(node.database, range).scan(Scan(range.start, range.end, limit = 1_000)).entries.sumOf { it.key.size + it.value.size.toLong() } }

        RangeSplitter(
            maxRangeBytes = settings.maxRangeBytes,
            replicas = node.replicas,
            executor = node.executor,
            clock = loop.clock,
            estimate = estimate,
            findSplit = { range, isWorthwhile -> SplitData(node.database).findSplit(range, settings, isWorthwhile) },
            split = { replica, key -> recordSplit(settings, replica, key) },
        ).start()
    }

    /** Records the proposal and its answer before the checker sees any client evidence of the split. */
    private fun recordSplit(settings: AutoSplit, replica: Replica, key: Bytes): CompletableFuture<Unit> {
        assertEquals(key, settings.keyGrouping.startOf(key), "the split key lies inside a group")
        val call = Call(Request.Split(key), loop.historyStep())
        automaticSplits += call

        val split = replica.split(key, CallTime())
        split.whenComplete { _, failure ->
            when (failure) {
                null -> {
                    call.response = WriteResult.Applied
                    call.end = loop.historyStep()
                }
                is StoreException.Unavailable, is CallMovedException -> automaticSplits -= call
                is StoreException.OutcomeUnknown -> call.isOutcomeUnknown = true
                else -> loop.after(0) { throw AssertionError("automatic split failed", failure) }
            }
        }

        return split
    }
}
