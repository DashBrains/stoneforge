package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.storage.KeyRange
import java.util.concurrent.CompletableFuture

/** Runs the cluster until [future] completes, then returns its value or throws its failure. */
internal fun <T> SimulatedCluster.await(future: CompletableFuture<T>): T {
    check(loop.runUntil(30_000, future::isDone)) { "the call did not finish within 30 simulated seconds" }

    return future.join()
}

internal fun SimulatedCluster.runningNode(id: String): SimulatedNode = checkNotNull(node(id)) { "$id is down" }

/** Runs the cluster until the last node that became the leader of [range] can confirm a strong read. */
internal fun SimulatedCluster.awaitLeader(range: KeyRange = ranges.single()): SimulatedNode {
    repeat(300) {
        val leader = lastLeaderOf(range)
        if (leader != null) {
            val probe = leader.store.get(range.start)
            loop.runUntil(200, probe::isDone)
            if (probe.isDone && !probe.isCompletedExceptionally && lastLeaderOf(range) == leader) return leader
        }
        loop.runFor(100)
    }

    error("no leader within 30 simulated seconds")
}

/** Runs the cluster until every node that runs knows that all founders are registered. */
internal fun SimulatedCluster.awaitRegistration() {
    val isRegistered = { runningNodes.all { node -> founders.all { node.membership.nodes[it] != null } } }

    check(loop.runUntil(60_000, isRegistered)) { "not every founder registered: ${runningNodes.map { it.id to it.membership.nodes }}" }
}
