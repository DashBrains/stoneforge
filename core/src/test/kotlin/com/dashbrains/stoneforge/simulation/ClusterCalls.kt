package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import java.util.concurrent.CompletableFuture

/** Runs the cluster until [future] completes, then returns its value or throws its failure. */
internal fun <T> SimulatedCluster.await(future: CompletableFuture<T>): T {
    check(loop.runUntil(30_000, future::isDone)) { "the call did not finish within 30 simulated seconds" }

    return future.join()
}

/** Runs the cluster until the last node that became the leader can confirm a strong read. */
internal fun SimulatedCluster.awaitLeader(): SimulatedCluster.Node {
    repeat(300) {
        val leader = lastLeader
        if (leader != null) {
            val probe = leader.replica.get(Bytes.EMPTY)
            loop.runUntil(200, probe::isDone)
            if (probe.isDone && !probe.isCompletedExceptionally && lastLeader == leader) return leader
        }
        loop.runFor(100)
    }

    error("no leader within 30 simulated seconds")
}
