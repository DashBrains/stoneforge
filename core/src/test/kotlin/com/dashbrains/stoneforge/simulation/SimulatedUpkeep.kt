package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.AutoSplit
import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.history.Call
import com.dashbrains.stoneforge.history.Request
import com.dashbrains.stoneforge.raft.CallTime
import com.dashbrains.stoneforge.raft.Replica
import com.dashbrains.stoneforge.range.LeaderBalancer
import com.dashbrains.stoneforge.range.RangeSplitter
import com.dashbrains.stoneforge.range.SplitData
import com.dashbrains.stoneforge.storage.AppliedState
import com.dashbrains.stoneforge.storage.CallMovedException
import com.dashbrains.stoneforge.storage.KeyRange
import java.util.Random
import java.util.concurrent.CompletableFuture
import kotlin.test.assertEquals

/** Runs on the nodes what a real node does from time to time. */
internal class SimulatedUpkeep(private val cluster: SimulatedCluster, private val balanceLeaders: Boolean, private val autoSplit: AutoSplit?) {

    /** The splits that a node proposed by itself, for the history of all calls. */
    val automaticSplits = mutableListOf<Call>()

    private val loop = cluster.loop

    fun startOn(node: SimulatedNode) {
        if (balanceLeaders) startBalancer(node)
        autoSplit?.let { startSplitter(node, it) }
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
