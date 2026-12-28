package com.dashbrains.stoneforge

import com.dashbrains.stoneforge.network.MAX_MESSAGE_BYTES
import com.dashbrains.stoneforge.network.NewNodeCheck
import com.dashbrains.stoneforge.network.PeerConnections
import com.dashbrains.stoneforge.network.PeerDirectory
import com.dashbrains.stoneforge.network.PeerRefusals
import com.dashbrains.stoneforge.network.PeerService
import com.dashbrains.stoneforge.network.describeCluster
import com.dashbrains.stoneforge.raft.Replica
import com.dashbrains.stoneforge.raft.ReplicaConfig
import com.dashbrains.stoneforge.raft.ReplicaRuntime
import com.dashbrains.stoneforge.raft.ReplicaTransport
import com.dashbrains.stoneforge.range.JoinedMembers
import com.dashbrains.stoneforge.range.LeaderBalancer
import com.dashbrains.stoneforge.range.NodeReplacement
import com.dashbrains.stoneforge.range.NodeReplicas
import com.dashbrains.stoneforge.range.RangeExecutors
import com.dashbrains.stoneforge.range.RangeRuntime
import com.dashbrains.stoneforge.range.RangeSplitter
import com.dashbrains.stoneforge.range.SplitData
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.KnownPeers
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.NodeIdentity
import com.dashbrains.stoneforge.storage.toPeerAddresses
import io.grpc.Server
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder
import io.microraft.RaftConfig
import io.opentelemetry.api.OpenTelemetry
import org.slf4j.LoggerFactory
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
 * A running member of a cluster. It keeps one copy of the store and accepts every call, whichever
 * node leads. A store call ends within about eight seconds, even if the cluster has no leader.
 */
class StoneforgeNode private constructor(
    internal val database: NodeDatabase,
    private val executors: RangeExecutors,
    private val connections: PeerConnections,
    private val knownPeers: KnownPeers,
    internal val replicas: NodeReplicas,
    private val replacement: NodeReplacement,
    private val balancer: LeaderBalancer,
    private val server: Server,
) : KeyValueStore by replicas.store, AutoCloseable {

    private var isClosed = false

    /**
     * Completes when the node no longer takes part in the cluster, because of [close] or because
     * it failed. The node logs the reason it stops.
     */
    val stopped: CompletableFuture<Unit> get() = replicas.stopped.copy()

    /**
     * Replaces a dead node across all ranges. Start the new node first with [NodeOptions.joinThrough].
     * Run one replacement at a time in the cluster. Until it ends, the cluster cannot tolerate
     * another node failure. The call can be repeated on this node or another one. It waits as
     * long as the new node or a majority does not answer. Cancelling stops after the current step.
     * It fails if the new node could not take over every range, and then names the nodes that keep the others.
     * [onProgress] receives a sentence when a step or the reason for waiting changes. It runs on a thread that
     * the node needs, so it must return quickly.
     */
    fun replaceNode(
        deadNodeId: String,
        newNodeId: String,
        newAddress: InetSocketAddress,
        onProgress: (String) -> Unit = {},
    ): CompletableFuture<Unit> = replacement.start(deadNodeId, newNodeId, newAddress, onProgress)

    /**
     * Stops the node and waits until its data is safe to open again. A callback of a call or of
     * [stopped] can run on a thread of the node, which cannot wait for itself. Close the node on
     * another thread. If this fails because the node is still busy, try again later.
     */
    override fun close() = close(STOP_TIMEOUT_SECONDS)

    internal fun close(timeoutSeconds: Long) {
        // Before taking the lock, because another thread can hold it while it waits for this callback to end.
        check(!executors.isCurrentThread) { "a callback cannot close the node it runs on, use another thread" }

        replacement.close()
        closeOnce(timeoutSeconds)
    }

    @Synchronized
    private fun closeOnce(timeoutSeconds: Long) {
        if (isClosed) return

        balancer.close()
        stopServer(server, timeoutSeconds)
        release(replicas, executors, connections, knownPeers, database, timeoutSeconds)
        isClosed = true
    }

    companion object {
        /** Opens the node's data and joins the cluster. The other nodes may start later. */
        fun start(options: NodeOptions): StoneforgeNode {
            val database = NodeDatabase.open(options.dataDirectory)
            val executors = RangeExecutors(options.nodeId)
            var connections: PeerConnections? = null
            var knownPeers: KnownPeers? = null
            var replicas: NodeReplicas? = null
            var server: Server? = null

            try {
                val identity = options.claimIdentity(database)
                val splitKeysHash = KeyRange.fingerprint(identity.splitKeys)
                val peers = KnownPeers(database)
                knownPeers = peers
                val failed = AtomicBoolean()
                val refusals = PeerRefusals {
                    val running = checkNotNull(replicas)
                    if (!running.isStopping && failed.compareAndSet(false, true)) {
                        logger.error(
                            "Node {} was refused by a majority of the current voters, because it was replaced or lost its data. Do not start it with this data again. Start the machine as a new node with an empty directory and a new ID if you still need it, and replace the old ID with it if no other node has done so.",
                            identity.nodeId,
                        )
                        running.stop()
                    }
                }
                val directory = PeerDirectory(
                    founders = identity.members,
                    settings = options.members,
                    contacts = identity.contacts,
                    members = { replicas?.joinedMembers() ?: JoinedMembers.NONE },
                    judges = refusals::judges,
                    nanoTime = System::nanoTime,
                )
                val transportConnections = PeerConnections(
                    options.nodeId, identity.instanceId, directory, splitKeysHash, System::nanoTime, peers::get,
                    onResponse = { peerId, response -> refusals.record(peerId, response.refusal, response.votersList.toPeerAddresses()) },
                    onDisconnect = { stream -> replicas?.connectionLost(stream) },
                )
                connections = transportConnections
                val raft = raftConfig(options)
                val random = SecureRandom()
                val clock = Clock.systemUTC()
                val upkeep = executors.forUpkeep()
                val routing = RangeRuntime(upkeep, clock, random, send = transportConnections::send)
                val running = NodeReplicas.open(identity, database, routing) { range, onRangesAdded ->
                    val transport = ReplicaTransport { target, message -> transportConnections.send(target, range.id, message) }

                    Replica.open(
                        ReplicaConfig(options.nodeId, identity.firstMembersOf(range), range, raft),
                        database,
                        ReplicaRuntime(executors.forRange(range), transport, clock, random, options.openTelemetry),
                        onRangesAdded,
                    )
                }
                replicas = running
                running.start().join()

                val peerService = PeerService(
                    nodeId = options.nodeId,
                    founders = identity.members,
                    directory = directory,
                    knownPeers = peers,
                    splitKeysHash = splitKeysHash,
                    voters = { directory.currentMembers().filterKeys(running.voters()::contains) },
                    description = {
                        val current = directory.currentMembers()
                        if (!running.isStopping && identity.nodeId in current) describeCluster(identity, options.members, current, peers::get) else null
                    },
                    onStorageFailure = { failure ->
                        if (!running.isStopping && failed.compareAndSet(false, true)) {
                            logger.error("node {} is stopping because it could not record a peer", identity.nodeId, failure)
                            running.stop()
                        }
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

                val replacement = NodeReplacement(
                    nodeId = identity.nodeId,
                    founders = identity.members,
                    members = directory::membersForTraffic,
                    hasMet = { peers[it] != null },
                    ranges = { running.all },
                    problemWith = NewNodeCheck(identity.nodeId, identity.instanceId, splitKeysHash)::problemWith,
                    isStopping = { running.isStopping },
                    executor = upkeep,
                    clock = clock,
                )
                val balancer = LeaderBalancer(
                    nodeId = identity.nodeId,
                    replicas = running::activeReplicas,
                    locations = running.locations,
                    executor = upkeep,
                    clock = clock,
                    random = random,
                )
                running.stopped.thenRun {
                    replacement.close()
                    balancer.close()
                    transportConnections.close()
                    peerServer.shutdownNow()
                }
                transportConnections.start(upkeep)
                balancer.start()

                options.autoSplit?.let { settings ->
                    val data = SplitData(database)
                    RangeSplitter(
                        maxRangeBytes = settings.maxRangeBytes,
                        replicas = running,
                        executor = upkeep,
                        clock = clock,
                        estimate = data::estimate,
                        findSplit = { range, isWorthwhile -> data.findSplit(range, settings, isWorthwhile) },
                    ).start()
                }

                return StoneforgeNode(database, executors, transportConnections, peers, running, replacement, balancer, peerServer)
            } catch (failure: Throwable) {
                try {
                    server?.let { stopServer(it, STOP_TIMEOUT_SECONDS) }
                    release(replicas, executors, connections, knownPeers, database, STOP_TIMEOUT_SECONDS)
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
            knownPeers: KnownPeers?,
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
            knownPeers?.close()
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
