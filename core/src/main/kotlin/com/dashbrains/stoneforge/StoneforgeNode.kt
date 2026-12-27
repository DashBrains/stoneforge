package com.dashbrains.stoneforge

import com.dashbrains.stoneforge.network.MAX_MESSAGE_BYTES
import com.dashbrains.stoneforge.network.PeerConnections
import com.dashbrains.stoneforge.network.PeerService
import com.dashbrains.stoneforge.raft.Replica
import com.dashbrains.stoneforge.raft.ReplicaConfig
import com.dashbrains.stoneforge.raft.ReplicaRuntime
import com.dashbrains.stoneforge.raft.ReplicaTransport
import com.dashbrains.stoneforge.range.LeaderBalancer
import com.dashbrains.stoneforge.range.NodeReplicas
import com.dashbrains.stoneforge.range.RangeExecutors
import com.dashbrains.stoneforge.range.RangeSplitter
import com.dashbrains.stoneforge.range.SplitData
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.NodeIdentity
import io.grpc.Server
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder
import io.microraft.RaftConfig
import io.opentelemetry.api.OpenTelemetry
import org.slf4j.LoggerFactory
import java.net.InetSocketAddress
import java.nio.file.Path
import java.security.SecureRandom
import java.time.Clock
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

private val logger = LoggerFactory.getLogger(StoneforgeNode::class.java)

private const val STOP_TIMEOUT_SECONDS = 30L

/** The settings of one node. Every node of a cluster needs the same [members], [splitKeys] and [autoSplit]. */
data class NodeOptions(
    val nodeId: String,
    /** The address of every node, this one included. Only the nodes themselves connect to it. */
    val members: Map<String, InetSocketAddress>,
    val dataDirectory: Path,
    /** How many log entries a range collects before it shortens its log. The node also keeps that many in memory. */
    val snapshotEntryCount: Int = 50_000,
    val openTelemetry: OpenTelemetry = OpenTelemetry.noop(),
    /**
     * Where a new range starts in a new cluster, in ascending order. Without any, one range holds all
     * keys. This setting cannot change once the cluster has been created. Use [KeyValueStore.split] to
     * cut ranges later. All keys of one write must lie in one range.
     */
    val splitKeys: List<Bytes> = emptyList(),
    /** Splits ranges that grow too large. Without it, only a caller splits a range. */
    val autoSplit: AutoSplit? = null,
) {
    init {
        require(nodeId in members) { "node $nodeId is not one of the members ${members.keys}" }
        require(snapshotEntryCount > 0) { "a snapshot needs at least one entry, got $snapshotEntryCount" }
        KeyRange.requireValid(splitKeys)
    }
}

/**
 * A running member of a cluster. It keeps one copy of the store and accepts every call, whichever
 * node leads. A call ends within about eight seconds, even if the cluster has no leader.
 */
class StoneforgeNode private constructor(
    private val database: NodeDatabase,
    private val executors: RangeExecutors,
    private val connections: PeerConnections,
    private val replicas: NodeReplicas,
    private val balancer: LeaderBalancer,
    private val server: Server,
) : KeyValueStore by replicas.store, AutoCloseable {

    private var isClosed = false

    /**
     * Completes when the node no longer takes part in the cluster, because of [close] or because
     * its storage failed. Close a failed node and start a new one, which recovers from the disk.
     */
    val stopped: CompletableFuture<Unit> get() = replicas.stopped.copy()

    /**
     * Stops the node and waits until its data is safe to open again. A callback of a call or of
     * [stopped] can run on a thread of the node, which cannot wait for itself. Close the node on
     * another thread. If this fails because the node is still busy, try again later.
     */
    override fun close() = close(STOP_TIMEOUT_SECONDS)

    internal fun close(timeoutSeconds: Long) {
        // Before taking the lock, because another thread can hold it while it waits for this callback to end.
        check(!executors.isCurrentThread) { "a callback cannot close the node it runs on, use another thread" }

        closeOnce(timeoutSeconds)
    }

    @Synchronized
    private fun closeOnce(timeoutSeconds: Long) {
        if (isClosed) return

        balancer.close()
        server.shutdownNow().awaitTermination(timeoutSeconds, TimeUnit.SECONDS)
        release(replicas, executors, connections, database, timeoutSeconds)
        isClosed = true
    }

    companion object {
        /** Opens the node's data and joins the cluster. The other nodes may start later. */
        fun start(options: NodeOptions): StoneforgeNode {
            val identity = NodeIdentity(options.nodeId, options.members.keys, options.splitKeys.toList())
            val splitKeysHash = KeyRange.fingerprint(identity.splitKeys)
            val database = NodeDatabase.open(options.dataDirectory)
            val executors = RangeExecutors(options.nodeId)
            val connections = PeerConnections(options.nodeId, options.members, splitKeysHash)
            var replicas: NodeReplicas? = null

            try {
                val raft = raftConfig(options)
                val random = SecureRandom()
                val clock = Clock.systemUTC()
                replicas = NodeReplicas.open(identity, database) { range, onRangesAdded ->
                    val transport = ReplicaTransport { target, message -> connections.send(target, range.id, message) }

                    Replica.open(
                        ReplicaConfig(options.nodeId, options.members.keys, range, raft),
                        database,
                        ReplicaRuntime(executors.forRange(range), transport, clock, random, options.openTelemetry),
                        onRangesAdded,
                    )
                }
                replicas.start().join()

                val peerService = PeerService(options.nodeId, options.members.keys, splitKeysHash, receiver = replicas::receive)
                val address = options.members.getValue(options.nodeId)
                val server = NettyServerBuilder.forAddress(InetSocketAddress(address.hostString, address.port))
                    .addService(peerService)
                    .maxInboundMessageSize(MAX_MESSAGE_BYTES)
                    .permitKeepAliveTime(1, TimeUnit.SECONDS)
                    .build()
                    .start()
                logger.info("node {} listens for other nodes on {}", options.nodeId, address)

                val balancer = LeaderBalancer(
                    nodeId = identity.nodeId,
                    members = identity.members,
                    replicas = replicas::activeReplicas,
                    executor = executors.forUpkeep(),
                    clock = clock,
                    random = random,
                )
                replicas.stopped.thenRun(balancer::close)
                balancer.start()

                options.autoSplit?.let { settings ->
                    val data = SplitData(database)
                    RangeSplitter(
                        maxRangeBytes = settings.maxRangeBytes,
                        replicas = replicas,
                        executor = executors.forUpkeep(),
                        clock = clock,
                        estimate = data::estimate,
                        findSplit = { range, isWorthwhile -> data.findSplit(range, settings, isWorthwhile) },
                    ).start()
                }

                return StoneforgeNode(database, executors, connections, replicas, balancer, server)
            } catch (failure: Throwable) {
                try {
                    release(replicas, executors, connections, database, STOP_TIMEOUT_SECONDS)
                } catch (cleanupFailure: Exception) {
                    failure.addSuppressed(cleanupFailure)
                }
                throw failure
            }
        }

        private fun release(
            replicas: NodeReplicas?,
            executors: RangeExecutors,
            connections: PeerConnections,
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
            connections.close()

            // Closing the database under a running task would crash the JVM.
            check(isIdle) { "the node did not stop in time, so its database stays open" }
            database.close()
        }

        /** Another node takes over three to six seconds after the leader disappears. */
        private fun raftConfig(options: NodeOptions) = RaftConfig.newBuilder()
            .setLeaderHeartbeatPeriodSecs(1)
            .setLeaderHeartbeatTimeoutSecs(3)
            .setLeaderElectionTimeoutMillis(500)
            .setCommitCountToTakeSnapshot(options.snapshotEntryCount)
            .setTransferSnapshotsFromFollowersEnabled(false)
            .build()
    }
}
