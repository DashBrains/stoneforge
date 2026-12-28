package com.dashbrains.stoneforge

import com.dashbrains.stoneforge.network.MAX_MESSAGE_BYTES
import com.dashbrains.stoneforge.network.NewNodeCheck
import com.dashbrains.stoneforge.network.NodeMessage
import com.dashbrains.stoneforge.network.PeerConnections
import com.dashbrains.stoneforge.network.PeerDirectory
import com.dashbrains.stoneforge.network.PeerService
import com.dashbrains.stoneforge.network.updateAddress
import com.dashbrains.stoneforge.planning.NodeContacts
import com.dashbrains.stoneforge.planning.RangePlanner
import com.dashbrains.stoneforge.raft.Replica
import com.dashbrains.stoneforge.raft.ReplicaConfig
import com.dashbrains.stoneforge.raft.ReplicaRuntime
import com.dashbrains.stoneforge.raft.ReplicaTransport
import com.dashbrains.stoneforge.range.LeaderBalancer
import com.dashbrains.stoneforge.range.LeavingNodes
import com.dashbrains.stoneforge.range.NodeRegistry
import com.dashbrains.stoneforge.range.NodeRemoval
import com.dashbrains.stoneforge.range.NodeReplicas
import com.dashbrains.stoneforge.range.OwnRegistration
import com.dashbrains.stoneforge.range.RangeChanges
import com.dashbrains.stoneforge.range.RangeExecutors
import com.dashbrains.stoneforge.range.RangeRuntime
import com.dashbrains.stoneforge.range.RangeSizes
import com.dashbrains.stoneforge.range.RangeSplitter
import com.dashbrains.stoneforge.range.SplitData
import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.KnownPeers
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.NodeList
import com.dashbrains.stoneforge.storage.NodeRecords
import com.dashbrains.stoneforge.storage.StoredNodeList
import com.dashbrains.stoneforge.storage.unresolved
import io.grpc.Server
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder
import io.microraft.RaftConfig
import io.opentelemetry.api.OpenTelemetry
import org.rocksdb.RocksDBException
import org.slf4j.LoggerFactory
import java.io.IOException
import java.net.InetSocketAddress
import java.security.SecureRandom
import java.time.Clock
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

private val logger = LoggerFactory.getLogger(StoneforgeNode::class.java)

private const val STOP_TIMEOUT_SECONDS = 30L

/**
 * A running member of a cluster. It keeps a copy of some ranges of the store, or of all in a small cluster. It accepts
 * every call and passes it on if another node has to answer. A store call ends within about eight seconds, even
 * if no node can answer it.
 */
class StoneforgeNode private constructor(
    internal val database: NodeDatabase,
    private val executors: RangeExecutors,
    private val connections: PeerConnections,
    private val knownPeers: KnownPeers,
    internal val nodes: StoredNodeList,
    internal val replicas: NodeReplicas,
    private val removal: NodeRemoval,
    internal val changes: RangeChanges,
    /** What runs from time to time. It ends together with the replicas. */
    private val upkeep: List<AutoCloseable>,
    private val server: Server,
) : KeyValueStore by replicas.store, AutoCloseable {

    private var isClosed = false

    /**
     * Completes when the node no longer takes part in the cluster, because of [close] or because
     * it failed. The node logs the reason it stops.
     */
    val stopped: CompletableFuture<Unit> get() = replicas.stopped.copy()

    /**
     * Marks a node as leaving and waits until the cluster removes it for good. Ask a different node from the one
     * being removed. If too few active nodes would remain, start a new one first with [NodeOptions.joinThrough].
     *
     * Once the cluster records the request, it goes on if the call is cancelled or this node stops.
     * Repeating the call waits for the same removal. [onProgress] receives each change in the reported progress.
     * It runs on a thread that the node needs, so it must return quickly.
     */
    fun removeNode(
        nodeId: String,
        onProgress: (String) -> Unit = {},
    ): CompletableFuture<Unit> = removal.start(nodeId, onProgress)

    /**
     * Stops the node and waits until its data is safe to open again. A callback of a call or of
     * [stopped] can run on a thread of the node, which cannot wait for itself. Close the node on
     * another thread. If this fails because the node is still busy, try again later.
     */
    override fun close() = close(STOP_TIMEOUT_SECONDS)

    internal fun close(timeoutSeconds: Long) {
        // Before taking the lock, because another thread can hold it while it waits for this callback to end.
        check(!executors.isCurrentThread) { "a callback cannot close the node it runs on, use another thread" }

        removal.close()
        changes.close()
        closeOnce(timeoutSeconds)
    }

    @Synchronized
    private fun closeOnce(timeoutSeconds: Long) {
        if (isClosed) return

        upkeep.forEach(AutoCloseable::close)
        stopServer(server, timeoutSeconds)
        release(replicas, executors, connections, listOf(knownPeers, nodes), database, timeoutSeconds)
        isClosed = true
    }

    companion object {
        /** Opens the node's data and joins the cluster. The other nodes may start later. */
        fun start(options: NodeOptions): StoneforgeNode {
            val database = NodeDatabase.open(options.dataDirectory)
            val executors = RangeExecutors(options.nodeId)
            var connections: PeerConnections? = null
            val tables = mutableListOf<AutoCloseable>()
            var replicas: NodeReplicas? = null
            var server: Server? = null

            try {
                val identity = options.claimIdentity(database)
                val peers = KnownPeers(database).also(tables::add)
                val nodes = StoredNodeList(database, identity).also(tables::add)
                val upkeep = executors.forUpkeep()
                val failed = AtomicBoolean()

                fun stopBecause(reason: String, failure: Throwable? = null) {
                    val running = replicas ?: return
                    if (running.isStopping || !failed.compareAndSet(false, true)) return

                    logger.error("node {} is stopping because {}", identity.nodeId, reason, failure)
                    running.stop()
                }

                fun learn(list: NodeList) {
                    try {
                        nodes.offer(list)
                    } catch (failure: Exception) {
                        if (failure !is RocksDBException && failure !is IOException) throw failure

                        stopBecause("it could not store the list of nodes", failure)
                    }
                }

                val directory = PeerDirectory(identity, options.members, nodes, peers)
                val transportConnections = PeerConnections(
                    options.nodeId, identity.instanceId, directory, identity.placementHash(), System::nanoTime,
                    nodes = nodes::current,
                    onNodeList = ::learn,
                    onDisconnect = { stream -> replicas?.connectionLost(stream) },
                )
                connections = transportConnections
                val raft = raftConfig(options)
                val random = SecureRandom()
                val clock = Clock.systemUTC()
                val splitData = SplitData(database)
                val sizes = RangeSizes(
                    ranges = { replicas?.activeReplicas().orEmpty().filter(Replica::canServe).map(Replica::range) },
                    estimate = splitData::estimate,
                    executor = upkeep,
                )
                val routing = RangeRuntime(
                    executors.forRouting(), System::nanoTime, random,
                    streams = transportConnections::streams, send = transportConnections::send, sendToNode = transportConnections::send,
                    sizeOf = sizes::get,
                )
                val running = NodeReplicas.open(identity, database, routing) { range, onRangesAdded, holdersUpToEndOf ->
                    val transport = ReplicaTransport { target, message -> transportConnections.send(target, range.id, message) }

                    val executor = executors.forRange(range)

                    Replica.open(
                        ReplicaConfig(options.nodeId, identity.firstMembersOf(range), range, raft, voterCount = identity.votersPerRange),
                        database,
                        ReplicaRuntime(executor, transport, clock, random, holdersUpToEndOf, options.openTelemetry, release = { executors.release(executor) }),
                        onRangesAdded,
                        onDataChanged = { state -> if (range.isCluster) nodes.offer(NodeRecords.read(state)) },
                    )
                }
                replicas = running
                nodes.exclusion?.let(::error)
                nodes.onChange = {
                    nodes.exclusion?.let(::stopBecause)
                    // The thread that brought the list can hold a lock of gRPC.
                    upkeep.schedule(transportConnections::refresh, 0, TimeUnit.MILLISECONDS)
                }
                running.start().join()

                val registry = NodeRegistry(
                    identity.members,
                    copies = identity.votersPerRange,
                    read = running::readNodes,
                    write = running::writeNodes,
                    onRead = ::learn,
                )
                val peerService = PeerService(
                    identity = identity,
                    directory = directory,
                    nodes = nodes::current,
                    onJoin = registry::join,
                    onStorageFailure = { failure -> stopBecause("it could not store the list of nodes or a peer", failure) },
                    onNodeMessage = { sender, message, onHandled ->
                        if (message is NodeMessage.Nodes) nodes.offer(message.list)
                        running.receive(sender, message, onHandled)
                    },
                    receiver = running::receive,
                )
                val address = options.members.getValue(options.nodeId)
                val peerServer = NettyServerBuilder.forAddress(InetSocketAddress(address.hostString, address.port))
                    .addService(peerService)
                    .maxInboundMessageSize(MAX_MESSAGE_BYTES)
                    .permitKeepAliveTime(1, TimeUnit.SECONDS)
                    .build()
                server = peerServer
                peerServer.start()
                logger.info("node {} listens for other nodes on {}", options.nodeId, address)

                val newNodeCheck = NewNodeCheck(identity, nodes::current, directory::reachableAddress)
                val removal = NodeRemoval(
                    ownId = identity.nodeId,
                    copies = identity.votersPerRange,
                    nodes = nodes::current,
                    reachable = { transportConnections.streams().keys },
                    ranges = { running.locations.all },
                    leave = registry::leave,
                    isStopping = { running.isStopping },
                    executor = upkeep,
                    clock = clock,
                )
                val leaving = LeavingNodes(
                    copies = identity.votersPerRange,
                    leadingTerm = { running.cluster?.takeIf(Replica::isLeading)?.holding()?.term },
                    nodes = nodes::current,
                    ranges = { running.locations.all },
                    advance = running::advance,
                    remove = registry::remove,
                    executor = upkeep,
                )
                val changes = RangeChanges(
                    nodes = nodes::current,
                    advance = running::advance,
                    problemWith = newNodeCheck::problemWith,
                    isStopping = { running.isStopping },
                    executor = upkeep,
                    clock = clock,
                )
                val balancer = LeaderBalancer(
                    nodeId = identity.nodeId,
                    voterCount = identity.votersPerRange,
                    replicas = running::activeReplicas,
                    locations = running.locations,
                    executor = upkeep,
                    clock = clock,
                    random = random,
                )
                val registration = OwnRegistration(
                    own = ClusterNode(identity.nodeId, address.unresolved(), identity.instanceId),
                    nodes = nodes::current,
                    register = registry::register,
                    askNode = { id, own ->
                        directory.reachableAddress(id)?.let { updateAddress(own, it) } ?: CompletableFuture.failedFuture(StoreException.Unavailable())
                    },
                    onNodeList = ::learn,
                    executor = upkeep,
                )
                val planner = RangePlanner(
                    nodeId = identity.nodeId,
                    voterCount = identity.votersPerRange,
                    isLeading = { !running.isStopping && running.cluster?.isLeading == true },
                    nodes = nodes::current,
                    memberIds = directory::members,
                    contacts = NodeContacts({ directory.members() - identity.nodeId }, { transportConnections.streams().keys }, System::nanoTime),
                    locations = running.locations,
                    change = changes::start,
                    lostAfter = options.replaceLostNodesAfter,
                    executor = upkeep,
                    nanoTime = System::nanoTime,
                )
                val upkeepTasks = listOf(balancer, registration, leaving, sizes, planner)
                running.stopped.thenRun {
                    removal.close()
                    changes.close()
                    upkeepTasks.forEach(AutoCloseable::close)
                    transportConnections.close()
                    peerServer.shutdownNow()
                }
                transportConnections.start(upkeep)
                registration.start()
                balancer.start()
                leaving.start()
                sizes.start()
                planner.start()

                options.autoSplit?.let { settings ->
                    RangeSplitter(
                        maxRangeBytes = settings.maxRangeBytes,
                        replicas = running,
                        executor = upkeep,
                        clock = clock,
                        estimate = splitData::estimate,
                        findSplit = { range, isWorthwhile -> splitData.findSplit(range, settings, isWorthwhile) },
                    ).start()
                }

                return StoneforgeNode(database, executors, transportConnections, peers, nodes, running, removal, changes, upkeepTasks, peerServer)
            } catch (failure: Throwable) {
                try {
                    server?.let { stopServer(it, STOP_TIMEOUT_SECONDS) }
                    release(replicas, executors, connections, tables, database, STOP_TIMEOUT_SECONDS)
                } catch (cleanupFailure: Exception) {
                    failure.addSuppressed(cleanupFailure)
                }
                throw failure
            }
        }

        private fun stopServer(server: Server, timeoutSeconds: Long) {
            check(server.shutdownNow().awaitTermination(timeoutSeconds, TimeUnit.SECONDS)) {
                "the peer server did not stop within $timeoutSeconds seconds"
            }
        }

        private fun release(
            replicas: NodeReplicas?,
            executors: RangeExecutors,
            connections: PeerConnections?,
            tables: List<AutoCloseable>,
            database: NodeDatabase,
            timeoutSeconds: Long,
        ) {
            try {
                replicas?.stop()?.get(timeoutSeconds, TimeUnit.SECONDS)
            } catch (busy: TimeoutException) {
                // The executors have to stay, because the replicas still need them to stop and to fail the calls that wait.
                throw IllegalStateException("the node is still busy after $timeoutSeconds seconds", busy)
            }
            val isIdle = executors.shutdown(timeoutSeconds)
            connections?.close()

            // Closing the database under a running task would crash the JVM.
            check(isIdle) { "the node did not stop in time, so its database stays open" }
            tables.forEach(AutoCloseable::close)
            database.close()
        }

        /** Another node usually takes over three to six seconds after the leader disappears. */
        private fun raftConfig(options: NodeOptions) = RaftConfig.newBuilder()
            .setLeaderHeartbeatPeriodSecs(1)
            .setLeaderHeartbeatTimeoutSecs(3)
            .setLeaderElectionTimeoutMillis(500)
            .setCommitCountToTakeSnapshot(options.snapshotEntryCount)
            .setTransferSnapshotsFromFollowersEnabled(false)
            .build()
    }
}
