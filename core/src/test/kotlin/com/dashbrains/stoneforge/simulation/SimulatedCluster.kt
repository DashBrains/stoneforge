package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.AutoSplit
import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.NodeOptions
import com.dashbrains.stoneforge.raft.Replica
import com.dashbrains.stoneforge.raft.ReplicaConfig
import com.dashbrains.stoneforge.raft.ReplicaRuntime
import com.dashbrains.stoneforge.raft.ReplicaTransport
import com.dashbrains.stoneforge.range.NodeReplicas
import com.dashbrains.stoneforge.range.RangeRuntime
import com.dashbrains.stoneforge.storage.DEFAULT_COPIES
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.NodeIdentity
import com.dashbrains.stoneforge.storage.NodeRecords
import com.dashbrains.stoneforge.storage.copyAfterPowerLoss
import io.microraft.RaftConfig
import org.rocksdb.Statistics
import java.net.InetSocketAddress
import java.nio.file.Path
import java.time.Duration
import java.util.Random

/**
 * Nodes with real RocksDB databases, a virtual clock and an unreliable [network].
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
    balanceLeaders: Boolean = false,
    autoSplit: AutoSplit? = null,
    /** How many nodes keep each range. All of them do by default. */
    val copies: Int = nodeCount or 1,
    /** How long each sync of a disk takes. */
    private val syncMillis: Long = 0,
    /** How long a node can be out of reach until the others replace its copies. Without it, nothing plans changes. */
    replaceLostNodesAfter: Duration? = null,
) : AutoCloseable {

    val loop = EventLoop()
    val random = Random(seed)
    val network = SimulatedNetwork(this)
    val upkeep = SimulatedUpkeep(this, balanceLeaders, autoSplit, replaceLostNodesAfter)

    /** The nodes that created the cluster. */
    val founders = (1..nodeCount).map { "n$it" }

    /** The nodes that belong to the cluster, whether they run or not. [lose] and [join] change it. */
    var nodeIds = founders
        private set

    /** The ranges that the cluster starts with. Splits add others. */
    val ranges = KeyRange.cutAt(splitKeys)

    // The network owns these. Most tests need them.
    var messageFaultRate by network::messageFaultRate
    var streamFaultRate by network::streamFaultRate
    var extraDelayMillis by network::extraDelayMillis
    val traffic: RangeTraffic get() = network.traffic
    val dataTransfers: Map<Long, Int> get() = network.dataTransfers
    val dataTransferCount: Int get() = dataTransfers.values.sum()
    val leadershipRequests: MutableList<LeadershipRequest> get() = network.leaders.requests

    /** Lets the nodes ignore what the list and the known peers say about a sender, to show what that protects from. */
    var admitsEveryone = false

    /** As if the founders could not register, because the cluster range has no leader yet. */
    var isRegistrationPaused = false

    /** Runs when a node opens a replica, also for a range that it has just become a member of. What it needs is on the disk by then. */
    var onReplicaOpened: (SimulatedNode, KeyRange) -> Unit = { _, _ -> }

    private val raftConfig = RaftConfig.newBuilder()
        .setLeaderHeartbeatPeriodSecs(1)
        .setLeaderHeartbeatTimeoutSecs(3)
        .setLeaderElectionTimeoutMillis(500)
        .setCommitCountToTakeSnapshot(20)
        .setTransferSnapshotsFromFollowersEnabled(false)
        .build()
    private val running = mutableMapOf<String, SimulatedNode>()
    private val restarts = mutableMapOf<String, Int>()
    private val moves = mutableMapOf<String, Int>()

    val agreement = ReplicaAgreement()
    val lists = NodeListChecks()

    val runningNodes: List<SimulatedNode> get() = nodeIds.mapNotNull(running::get)

    /** The node that led the only range in the highest term so far, or `null` if it is down. */
    val lastLeader: SimulatedNode? get() = lastLeaderOf(ranges.single())

    init {
        nodeIds.forEach(::start)
    }

    fun node(id: String): SimulatedNode? = running[id]

    /** The node that led [range] in the highest term so far, or `null` if it is down. */
    fun lastLeaderOf(range: KeyRange): SimulatedNode? = running[network.leaders[range.id]?.nodeId]

    /** The node that led the range in the highest term so far, with that term. */
    fun lastLeadOf(rangeId: Long): Pair<String, Int>? = network.leaders[rangeId]?.let { it.nodeId to it.term }

    /** Splits the network between [ids] and the other nodes until [heal]. */
    fun isolate(ids: Set<String>) = network.isolate(ids)

    fun heal() = network.heal()

    /** Where the node listens. A message arrives only if its sender knows this address. */
    fun addressOf(id: String): InetSocketAddress = InetSocketAddress.createUnresolved("$id.example", 7_000 + (moves[id] ?: 0))

    /** Gives the node another address, which it uses from its next start on. */
    fun move(id: String) {
        check(id !in running) { "$id is running" }

        moves.merge(id, 1, Int::plus)
    }

    /** The settings of a node that joined later name nobody but itself. */
    fun optionsOf(id: String): NodeOptions {
        val isFounder = id in founders

        return NodeOptions(
            id, (if (isFounder) founders else listOf(id)).associateWith(::addressOf), diskOf(id),
            splitKeys = if (isFounder) splitKeys else emptyList(),
            joinThrough = if (isFounder) null else addressOf(founders.first()),
            copies = if (isFounder) copies else DEFAULT_COPIES,
        )
    }

    fun diskOf(id: String): Path = directory.resolve("$id-${restarts[id] ?: 0}")

    /** Does nothing for a lost node, whose restart the faults may have planned before. */
    fun start(id: String) {
        if (id in nodeIds) startOutside(id)
    }

    /** Starts a node that is not one of the [nodeIds] anymore. After [lose], a founder starts with an empty disk under its old ID. */
    fun startOutside(id: String) {
        check(id !in running) { "$id is already running" }

        val options = optionsOf(id)
        val statistics = if (syncMillis > 0) Statistics() else null
        val disk = statistics?.let { SimulatedDisk(loop, syncMillis, it) }
        val node = SimulatedNode(this, id, NodeDatabase.open(options.dataDirectory, statistics), options.dataDirectory, disk)
        val identity = options.claimIdentity(node.database) { _, _ -> error("$id has not joined") }
        node.membership = SimulatedMembership(this, node, identity, options.members)
        node.replicas = openReplicas(node, identity)
        running[id] = node
        node.started = node.replicas.start()
        node.membership.start()
        upkeep.startOn(node)
    }

    private fun openReplicas(node: SimulatedNode, identity: NodeIdentity): NodeReplicas {
        val routing = RangeRuntime(
            node.executor, loop.nanoTime, Random(random.nextLong()),
            streams = { network.streamsOf(node) },
            send = { target, rangeId, message -> network.send(node, target, rangeId, message) },
            sendToNode = { target, message -> network.send(node, target, message) },
            sizeOf = { range -> node.sizes?.get(range) },
        )

        return NodeReplicas.open(identity, node.database, routing) { range, onRangesAdded, holdersUpToEndOf ->
            val transport = ReplicaTransport { target, message -> network.send(node, target, range.id, message) }

            onReplicaOpened(node, range)
            Replica.open(
                ReplicaConfig(
                    node.id, identity.firstMembersOf(range), range, raftConfig,
                    maxDataPartBytes = 1, maxLogBatchBytes, voterCount = identity.votersPerRange,
                ),
                node.database,
                ReplicaRuntime(node.executor, transport, loop.clock, Random(random.nextLong()), holdersUpToEndOf),
                onRangesAdded,
                onDataChanged = { state -> if (range.isCluster) node.membership.learn(NodeRecords.read(state)) },
            )
        }
    }

    fun crash(id: String) {
        val node = disconnect(id) ?: return

        cutPower(id, node.database)
    }

    /** The next start finds what the node had synced. */
    fun cutPower(id: String, database: NodeDatabase) {
        val before = diskOf(id)
        restarts.merge(id, 1, Int::plus)
        database.copyAfterPowerLoss(before, diskOf(id))

        database.close()
        before.toFile().deleteRecursively()
    }

    /** Like [crash], but nobody counts on the node anymore. [startOutside] can bring it back with its disk. */
    fun retire(id: String) {
        nodeIds = nodeIds - id
        crash(id)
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

    private fun disconnect(id: String): SimulatedNode? {
        check(syncMillis == 0L) { "a crash during a sync is not simulated" }

        val node = running.remove(id) ?: return null
        node.stop()

        for (peer in running.values) peer.outgoing.remove(id)?.let(peer.replicas::connectionLost)

        return node
    }

    /**
     * Takes a new node through all steps of joining, then starts it. It belongs to no range until the leaders add it.
     * With [powerFails], its power can fail between any two steps.
     */
    fun join(id: String, powerFails: Boolean = false) {
        SimulatedJoin(this, id, powerFails).run()
        nodeIds = nodeIds + id
        start(id)
    }

    override fun close() {
        for (node in running.values) {
            node.stop()
            node.database.close()
        }
        running.clear()
    }
}
