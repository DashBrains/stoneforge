package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.raft.Replica
import com.dashbrains.stoneforge.raft.ReplicaConfig
import com.dashbrains.stoneforge.raft.ReplicaRuntime
import com.dashbrains.stoneforge.raft.ReplicaTransport
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.NodeIdentity
import java.nio.file.Path
import java.time.Clock
import java.util.Random
import java.util.concurrent.TimeUnit

/** Runs the only node of a cluster with real threads on the files in [data], and stops it after [use]. */
internal fun runSingleNode(
    identity: NodeIdentity,
    data: Path,
    executors: RangeExecutors = RangeExecutors("n1"),
    use: (NodeDatabase, NodeReplicas) -> Unit,
) = NodeDatabase.open(data).use { database ->
    val routing = RangeRuntime(executors.forRouting(), System::nanoTime, Random())
    val replicas = NodeReplicas.open(identity, database, routing) { range, onRangesAdded, _ ->
        val runtime = ReplicaRuntime(executors.forRange(range), ReplicaTransport { _, _ -> null }, Clock.systemUTC(), Random())
        Replica.open(ReplicaConfig("n1", setOf("n1"), range), database, runtime, onRangesAdded)
    }
    replicas.start().get(10, TimeUnit.SECONDS)

    try {
        use(database, replicas)
    } finally {
        replicas.stop().get(10, TimeUnit.SECONDS)
        check(executors.shutdown(timeoutSeconds = 10)) { "the node is still busy" }
    }
}
