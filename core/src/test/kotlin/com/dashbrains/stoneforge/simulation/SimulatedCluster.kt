package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.AutoSplit
import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.KeyValueStore
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.history.Call
import com.dashbrains.stoneforge.history.Request
import com.dashbrains.stoneforge.network.PeerMessageCodec
import com.dashbrains.stoneforge.raft.CallTime
import com.dashbrains.stoneforge.raft.PeerStream
import com.dashbrains.stoneforge.raft.Replica
import com.dashbrains.stoneforge.raft.ReplicaConfig
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.raft.ReplicaRuntime
import com.dashbrains.stoneforge.raft.ReplicaTransport
import com.dashbrains.stoneforge.range.LeaderBalancer
import com.dashbrains.stoneforge.range.NodeReplicas
import com.dashbrains.stoneforge.range.RangeRuntime
import com.dashbrains.stoneforge.range.RangeSplitter
import com.dashbrains.stoneforge.range.SplitData
import com.dashbrains.stoneforge.storage.AppliedState
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.NodeIdentity
import com.dashbrains.stoneforge.storage.OutsideRangeException
import com.dashbrains.stoneforge.storage.copyAfterPowerLoss
import io.microraft.RaftConfig
import io.microraft.executor.RaftNodeExecutor
import io.microraft.model.message.AppendEntriesRequest
import io.microraft.model.message.TriggerLeaderElectionRequest
import io.microraft.model.message.VoteRequest
import java.net.InetSocketAddress
import java.nio.file.Path
import java.util.Random
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals

/**
 * Nodes with real RocksDB databases, a virtual clock and an unreliable network.
 *
 * [crash] models a power loss, which loses every write the node had not synced.
 * Crashes fall between Raft tasks. A task can sync more than once, and a crash between two of
 * those syncs leaves a state on disk that this simulation never creates.
 */
internal class SimulatedCluster(
    private val seed: Long,
    private val directory: Path,
    nodeCount: Int = 3,
    private val splitKeys: List<Bytes> = emptyList(),
    /** Small, so that a node which is behind needs several messages to catch up. */
    private val maxLogBatchBytes: Int = 100,
    private val balanceLeaders: Boolean = false,
    private val autoSplit: AutoSplit? = null,
    val copies: Int = nodeCount or 1,
) : AutoCloseable {

    val loop = EventLoop()
    val random = Random(seed)
    val hasPartialPlacement = copies < nodeCount
    val traffic = RangeTraffic()

    var dropMessage: (String, String, Long, ReplicaMessage) -> Boolean = { _, _, _, _ -> false }

    /** The nodes that created the cluster. */
    val founders = (1..nodeCount).map { "n$it" }

    /** The nodes that belong to the cluster, whether they run or not. [lose] and [join] change it. */
    var nodeIds = founders
        private set

    /** The ranges that the cluster starts with. Splits add others. */
    val ranges = KeyRange.cutAt(splitKeys)

    /** By range, how often a node that was too far behind received the last part of another node's data. */
    val dataTransfers = mutableMapOf<Long, Int>()
    val dataTransferCount: Int get() = dataTransfers.values.sum()

    /** How many of the [dataTransfers] brought ranges along whose split the receiver had missed. */
    var missedSplitTransferCount = 0
        private set

    /** Every request to take over a range, in order. */
    val leadershipRequests = mutableListOf<LeadershipRequest>()
    var leadershipTransferCount = 0
        private set

    /** The chance of losing a message, and separately of delivering it twice or late. */
    var messageFaultRate = 0.0

    /** The chance that the stream of a message breaks soon after it, while both nodes keep running. */
    var streamFaultRate = 0.0
    var streamBreakCount = 0
        private set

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

    /** By range, the node that sent log entries in the highest term so far, which only a leader does. */
    private val lastLeaders = mutableMapOf<Long, Leader>()
    private val transferElections = mutableMapOf<Long, Leader>()

    val agreement = ReplicaAgreement()
    val automaticSplits = mutableListOf<Call>()

    val runningNodes: List<Node> get() = nodeIds.mapNotNull(running::get)

    /** The node that led the only range in the highest term so far, or `null` if it is down. */
    val lastLeader: Node? get() = lastLeaderOf(ranges.single())

    init {
        nodeIds.forEach(::start)
    }

    inner class Node(val id: String, val database: NodeDatabase, val databaseDirectory: Path) {
        var alive = true
        val outgoing = mutableMapOf<String, PeerStream>()
        val lastCheckedIndexes = mutableMapOf<Long, Long>()
        lateinit var replicas: NodeReplicas
        var balancer: LeaderBalancer? = null
        val store: KeyValueStore get() = replicas.store

        /** The replica of the only range. */
        val replica: Replica get() = replicas[ranges.single().id]
        val isRunning: Boolean get() = replicas.ranges.all { replicas[it.id].isRunning }
        val appliedIndexes: Map<KeyRange, Long> get() = replicas.ranges.associateWith { replicas[it.id].appliedIndex }

        /** Completes once the replicas have recovered from what is on their disk. They refuse reads until then. */
        lateinit var started: CompletableFuture<Unit>

        val executor = object : RaftNodeExecutor {
            override fun execute(task: Runnable) = runLater(0, task)

            /** MicroRaft submits only disk syncs, which can take longer than a round trip to another node. */
            override fun submit(task: Runnable) = runLater(random.nextLong(60), task)
            override fun schedule(task: Runnable, delay: Long, timeUnit: TimeUnit) = runLater(timeUnit.toMillis(delay), task)
        }

        private fun runLater(delayMillis: Long, task: Runnable) = loop.after(delayMillis) {
            if (alive) {
                task.run()
                agreement.check(this)
            }
        }
    }

    fun node(id: String): Node? = running[id]

    /** The node that led [range] in the highest term so far, or `null` if it is down. */
    fun lastLeaderOf(range: KeyRange): Node? = running[lastLeaders[range.id]?.nodeId]

    /** The node that led the range in the highest term so far, with that term. */
    fun lastLeadOf(rangeId: Long): Pair<String, Int>? = lastLeaders[rangeId]?.let { it.nodeId to it.term }

    /** Where the other nodes would reach the node. The simulated network does not need it. */
    fun addressOf(id: String): InetSocketAddress = InetSocketAddress.createUnresolved("$id.example", 7_000)

    /** Does nothing for a lost node, whose restart the faults may have planned before. */
    fun start(id: String) {
        if (id !in nodeIds) return

        check(id !in running) { "$id is already running" }

        val databaseDirectory = directory.resolve("$id-${restarts[id] ?: 0}")
        val node = Node(id, NodeDatabase.open(databaseDirectory), databaseDirectory)
        val identity = NodeIdentity(id, founders.toSet(), splitKeys, copies = copies, instanceId = 1)
        val routing = RangeRuntime(
            node.executor, loop.clock, Random(seed xor id.hashCode().toLong() xor (restarts[id] ?: 0).toLong()),
            streams = {
                if (hasPartialPlacement) running.keys.filter { it != id }.associateWith { node.outgoing.getOrPut(it, ::PeerStream) }
                else emptyMap()
            },
            send = { target, rangeId, message -> deliver(id, target, rangeId, message) },
        )
        node.replicas = NodeReplicas.open(identity, node.database, routing) { range, onRangesAdded ->
            val transport = ReplicaTransport { target, message -> deliver(id, target, range.id, message) }

            Replica.open(
                ReplicaConfig(id, identity.firstMembersOf(range), range, raftConfig, maxDataPartBytes = 1, maxLogBatchBytes),
                node.database,
                ReplicaRuntime(node.executor, transport, loop.clock, Random(random.nextLong())),
                onRangesAdded,
            )
        }
        running[id] = node
        node.started = node.replicas.start()
        if (balanceLeaders) {
            val balancer = LeaderBalancer(
                nodeId = id,
                replicas = node.replicas::activeReplicas,
                locations = node.replicas.locations,
                executor = node.executor,
                clock = loop.clock,
                random = Random(random.nextLong()),
            )
            node.balancer = balancer
            node.started.thenRun(balancer::start)
        }
        autoSplit?.let { settings ->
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
                is StoreException.Unavailable, is OutsideRangeException -> automaticSplits -= call
                is StoreException.OutcomeUnknown -> call.isOutcomeUnknown = true
                else -> loop.after(0) { throw AssertionError("automatic split failed", failure) }
            }
        }

        return split
    }

    fun crash(id: String) {
        val node = disconnect(id) ?: return

        val restart = (restarts[id] ?: 0) + 1
        restarts[id] = restart
        node.database.copyAfterPowerLoss(node.databaseDirectory, directory.resolve("$id-$restart"))

        node.database.close()
        node.databaseDirectory.toFile().deleteRecursively()
    }

    /** Destroys a node and its disk. Only [join] starts it again, with an empty one. */
    fun lose(id: String) {
        nodeIds = nodeIds - id
        // The next start looks for the disk under the next number, and finds none.
        restarts[id] = (restarts[id] ?: 0) + 1

        val node = disconnect(id) ?: return
        node.database.close()
        node.databaseDirectory.toFile().deleteRecursively()
    }

    private fun disconnect(id: String): Node? {
        val node = running.remove(id) ?: return null
        node.balancer?.close()
        node.alive = false

        for (peer in running.values) peer.outgoing.remove(id)?.let(peer.replicas::connectionLost)

        return node
    }

    /** Starts a node with an empty disk. It belongs to no range until the leaders add it. */
    fun join(id: String) {
        nodeIds = nodeIds + id
        start(id)
    }

    /** Whether [node] can answer reads of [key], or of all keys without one. A node that joined later has no data at first. */
    fun hasData(node: Node, key: Bytes? = null): Boolean =
        node.id in founders || node.appliedIndexes.all { (range, index) -> index > 0 || key != null && key !in range }

    /** Splits the network between [ids] and the other nodes until [heal]. */
    fun isolate(ids: Set<String>) {
        isolated = ids
    }

    fun heal() {
        isolated = emptySet()
    }

    override fun close() {
        runningNodes.forEach { node ->
            node.balancer?.close()
            node.alive = false
            node.database.close()
        }
        running.clear()
    }

    /**
     * Like a real connection, it notices at once that a node is down, but not that a message was lost on the way.
     * It also encodes the messages, because a node stores log entries as the bytes that it received.
     */
    private fun deliver(from: String, to: String, rangeId: Long, message: ReplicaMessage): PeerStream? {
        val raftMessage = (message as? ReplicaMessage.Raft)?.message
        if (raftMessage is TriggerLeaderElectionRequest) {
            val isVoter = to in running.getValue(from).replicas[rangeId].committedMembers.voting
            leadershipRequests += LeadershipRequest(rangeId, to, hasFetchedData = rangeId in dataTransfers, isVoter)
        }
        // Only a transfer starts a non-sticky election. Count it once its candidate becomes leader.
        if (raftMessage is VoteRequest && !raftMessage.isSticky) transferElections[rangeId] = Leader(from, raftMessage.term)
        if (raftMessage is AppendEntriesRequest && raftMessage.term > (lastLeaders[rangeId]?.term ?: 0)) {
            lastLeaders[rangeId] = Leader(from, raftMessage.term)
            val election = transferElections.remove(rangeId)
            if (election?.nodeId == from && election.term == raftMessage.term) leadershipTransferCount++
        }

        val receiver = running[to] ?: return null
        val sender = running.getValue(from)
        val stream = sender.outgoing.getOrPut(to, ::PeerStream)
        if (random.nextDouble() < streamFaultRate) loop.after(random.nextLong(30)) { breakStream(sender, to, stream) }
        val extraDelay = extraDelayMillis(from, to)
        traffic.sent(sender, to, rangeId, message)
        if (extraDelay == null || isUnlucky() || dropMessage(from, to, rangeId, message)) {
            traffic.lost(message)
            return stream
        }

        val encoded = PeerMessageCodec.encode(rangeId, message)
        val isRepeated = message !is ReplicaMessage.ChangeRequest && isUnlucky()
        repeat(if (isRepeated) 2 else 1) {
            loop.after(extraDelay + messageDelayMillis()) {
                val connected = (from in isolated) == (to in isolated)
                if (connected && receiver.alive) {
                    traffic.delivered(receiver, rangeId, message)
                    receiver.replicas.receive(from, rangeId, PeerMessageCodec.decode(from, encoded), onHandled = {})
                    if (message is ReplicaMessage.Data && message.part.nextKey == null) {
                        dataTransfers.merge(rangeId, 1, Int::plus)
                        if (message.part.rangeId != rangeId) missedSplitTransferCount++
                    }
                } else {
                    traffic.lost(message)
                }
            }
        }

        return stream
    }

    /** The messages on their way can still arrive, so the receiver may have a change whose sender saw the break. */
    private fun breakStream(sender: Node, to: String, stream: PeerStream) {
        if (!sender.alive || !sender.outgoing.remove(to, stream)) return

        streamBreakCount++
        sender.replicas.connectionLost(stream)
    }

    /** An unlucky message arrives after the election timeout, when the cluster may have a new leader. */
    private fun messageDelayMillis(): Long = if (isUnlucky()) random.nextLong(3_000) else 1 + random.nextLong(20)

    private fun isUnlucky(): Boolean = random.nextDouble() < messageFaultRate

    /** [hasFetchedData] says whether some node had already fetched the data of the range, and [isVoter] whether the target votes in it. */
    class LeadershipRequest(val rangeId: Long, val target: String, val hasFetchedData: Boolean, val isVoter: Boolean)

    private class Leader(val nodeId: String, val term: Int)
}
