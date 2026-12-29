package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.KeyValueStore
import com.dashbrains.stoneforge.planning.RangePlanner
import com.dashbrains.stoneforge.raft.PeerStream
import com.dashbrains.stoneforge.raft.Replica
import com.dashbrains.stoneforge.range.LeaderBalancer
import com.dashbrains.stoneforge.range.NodeReplicas
import com.dashbrains.stoneforge.range.RangeChanges
import com.dashbrains.stoneforge.range.RangeSizes
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeDatabase
import io.microraft.executor.RaftNodeExecutor
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** One run of a node, from its start to its stop or crash. */
internal class SimulatedNode(
    private val cluster: SimulatedCluster,
    val id: String,
    val database: NodeDatabase,
    val databaseDirectory: Path,
    /** Is `null` if syncs take no time. */
    private val disk: SimulatedDisk?,
) {
    var alive = true
        private set
    val outgoing = mutableMapOf<String, PeerStream>()
    val lastCheckedIndexes = mutableMapOf<Long, Long>()
    lateinit var replicas: NodeReplicas
    lateinit var membership: SimulatedMembership
    var balancer: LeaderBalancer? = null
    var sizes: RangeSizes? = null
    var planner: RangePlanner? = null
    val store: KeyValueStore get() = replicas.store

    /** The replica of the only range. */
    val replica: Replica get() = replicas[cluster.ranges.single().id]

    /** The replicas of all ranges that the node holds, the one with the list of nodes included. */
    val held: List<Replica> get() = listOfNotNull(replicas.cluster) + replicas.all
    val isRunning: Boolean get() = !replicas.isStopping && held.all(Replica::isRunning)
    val appliedIndexes: Map<KeyRange, Long> get() = replicas.all.associate { it.range to it.appliedIndex }

    /** Completes once the replicas have recovered from what is on their disk. They refuse reads until then. */
    lateinit var started: CompletableFuture<Unit>

    val executor = object : RaftNodeExecutor {
        override fun execute(task: Runnable) = runLater(0, task)

        /** MicroRaft submits only disk syncs, which can take longer than a round trip to another node. */
        override fun submit(task: Runnable) = runLater(cluster.random.nextLong(60), task)
        override fun schedule(task: Runnable, delay: Long, timeUnit: TimeUnit) = runLater(timeUnit.toMillis(delay), task)
    }

    val changes = RangeChanges(
        nodes = { membership.nodes },
        advance = { rangeId, plan -> replicas.advance(rangeId, plan) },
        problemWith = { target ->
            when {
                membership.nodes[target]?.isRemoved == true -> CompletableFuture.failedFuture(IllegalArgumentException("$target was removed"))
                cluster.node(target)?.isRunning != true -> CompletableFuture.completedFuture("$target does not answer")
                else -> CompletableFuture.completedFuture(null)
            }
        },
        isStopping = { !alive || replicas.isStopping },
        executor = executor,
        clock = cluster.loop.clock,
    )

    /** Whether the node answers a weak read of the [key] from its own data. Otherwise it has to ask another node. */
    fun servesItself(key: Bytes): Boolean = replicas.all.any { key in it.range && it.canServe }

    /** How long the disk holds back what the running task sends and plans. */
    val diskDelayMillis: Long get() = disk?.delayMillis ?: 0

    /** Ends all work of the node. Its database stays open. */
    fun stop() {
        balancer?.close()
        sizes?.close()
        planner?.close()
        alive = false
        membership.close()
        changes.close()
        disk?.close()
    }

    private fun runLater(delayMillis: Long, task: Runnable) = cluster.loop.after(diskDelayMillis + delayMillis) {
        if (disk == null) runNow(task) else disk.run { runNow(task) }
    }

    private fun runNow(task: Runnable) {
        if (alive) {
            task.run()
            cluster.agreement.check(this)
        }
    }
}
