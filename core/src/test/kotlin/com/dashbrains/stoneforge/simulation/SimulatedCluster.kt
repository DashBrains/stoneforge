package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.raft.Replica
import com.dashbrains.stoneforge.raft.ReplicaConfig
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.raft.ReplicaRuntime
import com.dashbrains.stoneforge.raft.ReplicaTransport
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.copyAfterPowerLoss
import io.microraft.RaftConfig
import io.microraft.executor.RaftNodeExecutor
import io.microraft.model.message.AppendEntriesRequest
import java.nio.file.Path
import java.util.Random
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * Replicas with real RocksDB databases, a virtual clock and an unreliable network.
 *
 * [crash] models a power loss, which loses every write the node had not synced.
 * Crashes fall between Raft tasks. A task can sync more than once, and a crash between two of
 * those syncs leaves a state on disk that this simulation never creates.
 */
internal class SimulatedCluster(seed: Long, private val directory: Path, nodeCount: Int = 3) : AutoCloseable {

    val loop = EventLoop()
    val random = Random(seed)
    val nodeIds = (1..nodeCount).map { "n$it" }

    /** How often a node that was too far behind received the last part of another node's data. */
    var dataTransferCount = 0
        private set

    /** The chance of losing a message, and separately of delivering it twice or late. */
    var messageFaultRate = 0.0

    /** How much later than usual a message from one node to another arrives, or `null` if it gets lost. */
    var extraDelayMillis: (from: String, to: String) -> Long? = { _, _ -> 0 }

    private val raftConfig = RaftConfig.newBuilder()
        .setLeaderHeartbeatPeriodSecs(1)
        .setLeaderHeartbeatTimeoutSecs(3)
        .setLeaderElectionTimeoutMillis(500)
        .setCommitCountToTakeSnapshot(20)
        .setTransferSnapshotsFromFollowersEnabled(false)
        .build()
    private val running = mutableMapOf<String, Node>()
    private val restarts = mutableMapOf<String, Int>()
    private var isolated = emptySet<String>()
    private var lastLeaderId: String? = null
    private var lastTerm = 0

    val agreement = ReplicaAgreement()

    val runningNodes: List<Node> get() = nodeIds.mapNotNull(running::get)

    /** The node that led in the highest term so far, or `null` if it is down. Only a leader sends log entries. */
    val lastLeader: Node? get() = running[lastLeaderId]

    init {
        nodeIds.forEach(::start)
    }

    inner class Node(val id: String, val database: NodeDatabase, val databaseDirectory: Path) {
        var alive = true
        var lastCheckedIndex = 0L
        lateinit var replica: Replica

        /** Completes once the replica has recovered from what is on its disk. It refuses reads until then. */
        lateinit var started: CompletableFuture<Unit>

        val executor = object : RaftNodeExecutor {
            override fun execute(task: Runnable) = runLater(0, task)

            /** MicroRaft submits only disk syncs, which can take longer than a round trip to another node. */
            override fun submit(task: Runnable) = runLater(random.nextLong(60), task)
            override fun schedule(task: Runnable, delay: Long, timeUnit: TimeUnit) = runLater(timeUnit.toMillis(delay), task)
        }

        val transport = ReplicaTransport { target, message -> deliver(id, target, message) }

        private fun runLater(delayMillis: Long, task: Runnable) = loop.after(delayMillis) {
            if (alive) {
                task.run()
                agreement.check(this)
            }
        }
    }

    fun node(id: String): Node? = running[id]

    fun start(id: String) {
        check(id !in running) { "$id is already running" }

        val databaseDirectory = directory.resolve("$id-${restarts[id] ?: 0}")
        val node = Node(id, NodeDatabase.open(databaseDirectory), databaseDirectory)
        node.replica = Replica.open(
            ReplicaConfig(id, nodeIds.toSet(), raftConfig, maxDataPartBytes = 1, maxLogBatchBytes = 100),
            node.database,
            ReplicaRuntime(node.executor, node.transport, loop.clock, Random(random.nextLong())),
        )
        running[id] = node
        node.started = node.replica.start()
    }

    fun crash(id: String) {
        val node = running.remove(id) ?: return
        node.alive = false

        val restart = (restarts[id] ?: 0) + 1
        restarts[id] = restart
        node.database.copyAfterPowerLoss(node.databaseDirectory, directory.resolve("$id-$restart"))

        node.database.close()
        node.databaseDirectory.toFile().deleteRecursively()
    }

    /** Splits the network between [ids] and the other nodes until [heal]. */
    fun isolate(ids: Set<String>) {
        isolated = ids
    }

    fun heal() {
        isolated = emptySet()
    }

    override fun close() {
        runningNodes.forEach { node ->
            node.alive = false
            node.database.close()
        }
        running.clear()
    }

    /** Like a real connection, it notices at once that a node is down, but not that a message was lost on the way. */
    private fun deliver(from: String, to: String, message: ReplicaMessage): Boolean {
        val raftMessage = (message as? ReplicaMessage.Raft)?.message
        if (raftMessage is AppendEntriesRequest && raftMessage.term > lastTerm) {
            lastLeaderId = from
            lastTerm = raftMessage.term
        }

        if (to !in running) return false
        val extraDelay = extraDelayMillis(from, to)
        if (extraDelay == null || isUnlucky()) return true

        val isRepeated = message !is ReplicaMessage.WriteRequest && isUnlucky()
        repeat(if (isRepeated) 2 else 1) {
            loop.after(extraDelay + messageDelayMillis()) {
                val connected = (from in isolated) == (to in isolated)
                if (connected && to in running) {
                    running.getValue(to).replica.receive(from, message)
                    if (message is ReplicaMessage.Data && message.part.nextKey == null) dataTransferCount++
                }
            }
        }

        return true
    }

    /** An unlucky message arrives after the election timeout, when the cluster may have a new leader. */
    private fun messageDelayMillis(): Long = if (isUnlucky()) random.nextLong(3_000) else 1 + random.nextLong(20)

    private fun isUnlucky(): Boolean = random.nextDouble() < messageFaultRate
}
