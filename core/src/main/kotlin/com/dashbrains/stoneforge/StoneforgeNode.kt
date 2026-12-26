package com.dashbrains.stoneforge

import com.dashbrains.stoneforge.network.MAX_MESSAGE_BYTES
import com.dashbrains.stoneforge.network.PeerConnections
import com.dashbrains.stoneforge.network.PeerService
import com.dashbrains.stoneforge.raft.Replica
import com.dashbrains.stoneforge.raft.ReplicaConfig
import com.dashbrains.stoneforge.raft.ReplicaExecutor
import com.dashbrains.stoneforge.raft.ReplicaRuntime
import com.dashbrains.stoneforge.storage.NodeDatabase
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

/** The settings of one node. Every node of a cluster needs the same [members]. */
data class NodeOptions(
    val nodeId: String,
    /** The address of every node, this one included. Only the nodes themselves connect to it. */
    val members: Map<String, InetSocketAddress>,
    val dataDirectory: Path,
    /** How many log entries a node collects before it shortens its log. It also keeps that many in memory. */
    val snapshotEntryCount: Int = 50_000,
    val openTelemetry: OpenTelemetry = OpenTelemetry.noop(),
) {
    init {
        require(nodeId in members) { "node $nodeId is not one of the members ${members.keys}" }
        require(snapshotEntryCount > 0) { "a snapshot needs at least one entry, got $snapshotEntryCount" }
    }
}

/**
 * A running member of a cluster. It keeps one copy of the store and accepts every call, whichever
 * node leads. A call ends within about eight seconds, even if the cluster has no leader.
 */
class StoneforgeNode private constructor(
    private val database: NodeDatabase,
    private val executor: ReplicaExecutor,
    private val connections: PeerConnections,
    private val replica: Replica,
    private val server: Server,
) : KeyValueStore by replica, AutoCloseable {

    private var isClosed = false

    /**
     * Completes when the node no longer takes part in the cluster, because of [close] or because
     * its storage failed. Close a failed node and start a new one, which recovers from the disk.
     */
    val stopped: CompletableFuture<Unit> get() = replica.stopped.copy()

    /**
     * Stops the node and waits until its data is safe to open again. A callback of a call or of
     * [stopped] can run on the node's own thread, which cannot wait for itself. Close the node on
     * another thread. If this fails because the node is still busy, try again later.
     */
    override fun close() = close(STOP_TIMEOUT_SECONDS)

    @Synchronized
    internal fun close(timeoutSeconds: Long) {
        if (isClosed) return
        check(!executor.isCurrentThread) { "a callback cannot close the node it runs on, use another thread" }

        server.shutdownNow().awaitTermination(timeoutSeconds, TimeUnit.SECONDS)
        release(replica, executor, connections, database, timeoutSeconds)
        isClosed = true
    }

    companion object {
        /** Opens the node's data and joins the cluster. The other nodes may start later. */
        fun start(options: NodeOptions): StoneforgeNode {
            val database = NodeDatabase.open(options.dataDirectory)
            val executor = ReplicaExecutor(options.nodeId)
            val connections = PeerConnections(options.nodeId, options.members)
            var replica: Replica? = null

            try {
                replica = Replica.open(
                    ReplicaConfig(options.nodeId, options.members.keys, raftConfig(options)),
                    database,
                    ReplicaRuntime(executor, connections, Clock.systemUTC(), SecureRandom(), options.openTelemetry),
                )
                replica.start().join()

                val peerService = PeerService(options.nodeId, options.members.keys, replica::receive) { task -> executor.execute(task) }
                val address = options.members.getValue(options.nodeId)
                val server = NettyServerBuilder.forAddress(InetSocketAddress(address.hostString, address.port))
                    .addService(peerService)
                    .maxInboundMessageSize(MAX_MESSAGE_BYTES)
                    .permitKeepAliveTime(1, TimeUnit.SECONDS)
                    .build()
                    .start()
                logger.info("node {} listens for other nodes on {}", options.nodeId, address)

                return StoneforgeNode(database, executor, connections, replica, server)
            } catch (failure: Throwable) {
                try {
                    release(replica, executor, connections, database, STOP_TIMEOUT_SECONDS)
                } catch (cleanupFailure: Exception) {
                    failure.addSuppressed(cleanupFailure)
                }
                throw failure
            }
        }

        private fun release(
            replica: Replica?,
            executor: ReplicaExecutor,
            connections: PeerConnections,
            database: NodeDatabase,
            timeoutSeconds: Long,
        ) {
            try {
                replica?.stop()?.get(timeoutSeconds, TimeUnit.SECONDS)
            } catch (busy: TimeoutException) {
                // The executor has to stay, because the replica still needs it to stop and to fail the calls that wait.
                throw IllegalStateException("the node is still busy after $timeoutSeconds seconds", busy)
            }
            val isIdle = executor.shutdown(timeoutSeconds)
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
