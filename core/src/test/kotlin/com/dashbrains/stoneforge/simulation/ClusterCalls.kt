package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import java.util.concurrent.CompletableFuture

/** Runs the cluster until [future] completes, then returns its value or throws its failure. */
internal fun <T> SimulatedCluster.await(future: CompletableFuture<T>): T {
    check(loop.runUntil(30_000, future::isDone)) { "the call did not finish within 30 simulated seconds" }

    return future.join()
}

/** Runs the cluster until one node answers a linearizable read, which only a working leader can do. */
internal fun SimulatedCluster.awaitLeader(): SimulatedCluster.Node {
    repeat(300) {
        for (node in runningNodes) {
            val probe = node.replica.get(Bytes.EMPTY)
            loop.runUntil(200, probe::isDone)
            if (probe.isDone && !probe.isCompletedExceptionally) return node
        }
        loop.runFor(100)
    }

    error("no leader within 30 simulated seconds")
}
