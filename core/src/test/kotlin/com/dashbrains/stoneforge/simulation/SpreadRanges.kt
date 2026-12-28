package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.planning.ClusterView
import com.dashbrains.stoneforge.planning.NodeHealth
import com.dashbrains.stoneforge.planning.NodeView
import com.dashbrains.stoneforge.planning.RangeView
import com.dashbrains.stoneforge.planning.unevenNodes
import com.dashbrains.stoneforge.range.coarseSize
import com.dashbrains.stoneforge.storage.NodeState
import kotlin.test.fail

private const val CHECK_MILLIS = 500L

/** Runs the cluster until the planner has nothing left to do, with every range complete and the data spread over the nodes [ids]. */
internal fun SimulatedCluster.awaitSpread(ids: Set<String>, limitMillis: Long = 300_000) {
    val end = loop.nowMillis + limitMillis
    var problem = problemWithSpread(ids)
    while (problem != null) {
        if (loop.nowMillis > end) {
            val latest = upkeep.plannedChanges.takeLast(10).map { "${it.startMillis} ${it.host} ${it.rangeId} ${it.plan} ${it.result}" }
            fail("the ranges are not spread over $ids, because $problem: $latest")
        }

        loop.runFor(CHECK_MILLIS)
        problem = problemWithSpread(ids)
    }
}

/** Returns what is wrong with the ranges, or `null` if each is complete, on the nodes [ids] alone, and these have about the same load. */
internal fun SimulatedCluster.problemWithSpread(ids: Set<String>): String? {
    val waiting = runningNodes.filter { node -> node.isRunning && node.held.any { !it.canServe } }.map { it.id }
    if (waiting.isNotEmpty()) return "$waiting still wait for data"

    val replicas = finalReplicas()
    val voterCount = minOf(copies, founders.size)
    for ((range, copies) in replicas) {
        if (!copies.isComplete(voterCount)) return "range ${range.label} is not complete: ${copies.map { it.nodeId to it.committed }}"
        if (!ids.containsAll(copies.map { it.nodeId })) return "range ${range.label} is on ${copies.map { it.nodeId }}"
    }

    val ranges = replicas.map { (range, copies) ->
        val size = if (range.isCluster) 0 else coarseSize(simulatedSize(copies.first().entries.size))
        RangeView(range.id, copies.map { it.nodeId }.toSet(), sizeBytes = size)
    }
    return unevenNodes(ClusterView(voterCount, ids.associateWith { NodeView(NodeState.ACTIVE, NodeHealth.UP) }, ranges))
}
