package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.KeyValueStore
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.ScanPage
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.storage.AppliedState
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.ReceivedFile
import io.microraft.Ordered
import io.microraft.QueryPolicy
import io.microraft.RaftConfig
import io.microraft.RaftEndpoint
import io.microraft.RaftNode
import io.microraft.RaftNodeStatus
import io.microraft.exception.CannotReplicateException
import io.microraft.exception.NotLeaderException
import io.microraft.executor.RaftNodeExecutor
import io.microraft.lifecycle.RaftNodeLifecycleAware
import io.microraft.model.log.SnapshotChunk
import io.microraft.model.message.AppendEntriesRequest
import io.microraft.model.message.InstallSnapshotRequest
import io.microraft.model.message.RaftMessage
import io.microraft.persistence.RestoredRaftState
import io.microraft.transport.Transport
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.StatusCode
import org.slf4j.LoggerFactory
import java.time.Clock
import java.util.Optional
import java.util.Random
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.TimeUnit

private val logger = LoggerFactory.getLogger(Replica::class.java)

/** MicroRaft names each Raft group. There is one until ranges can split. */
internal const val GROUP_ID = "stoneforge"

internal data class ReplicaConfig(
    val nodeId: String,
    val members: Set<String>,
    val raft: RaftConfig = RaftConfig.newBuilder().setTransferSnapshotsFromFollowersEnabled(false).build(),
    /** A message to a node that is too far behind ends with the entry that brings its data to this size. */
    val maxDataPartBytes: Int = 1024 * 1024,
    /** A message with log entries ends with the entry that brings it to this size. */
    val maxLogBatchBytes: Int = 1024 * 1024,
) {
    init {
        require(maxDataPartBytes > 0) { "a data part needs a positive size, got $maxDataPartBytes" }
        require(maxLogBatchBytes > 0) { "a log batch needs a positive size, got $maxLogBatchBytes" }
        require(!raft.isTransferSnapshotsFromFollowersEnabled) { "data is fetched from one node, so disable transfers from followers" }
        require(nodeId in members) { "node $nodeId is not one of the members $members" }
    }
}

/**
 * What the host supplies so that a replica starts no threads and reads no clock of its own.
 *
 * [executor] must run one task at a time. When the database fails, the replica stops, fails every
 * waiting call and rethrows the failure from the task, so the executor must survive that.
 */
internal class ReplicaRuntime(
    val executor: RaftNodeExecutor,
    val transport: ReplicaTransport,
    val clock: Clock,
    val random: Random,
    val openTelemetry: OpenTelemetry = OpenTelemetry.noop(),
)

/** One node's copy of the store, kept in step with the other members through Raft. */
internal class Replica private constructor(
    private val config: ReplicaConfig,
    private val state: AppliedState,
    database: NodeDatabase,
    store: RocksRaftStore,
    restored: RestoredRaftState?,
    private val runtime: ReplicaRuntime,
) : KeyValueStore {

    /** Completes when the replica no longer takes part in the cluster, whether [stop] or a failure caused it. */
    val stopped = CompletableFuture<Unit>()

    private val tracer = runtime.openTelemetry.getTracer("com.dashbrains.stoneforge")

    private val node: RaftNode = RaftNode.newBuilder()
        .setGroupId(GROUP_ID)
        .setConfig(config.raft)
        .setExecutor(runtime.executor)
        .setTransport(RaftTransport(runtime.transport, config.maxLogBatchBytes, onStopped = { stopped.complete(Unit) }))
        .setClock(runtime.clock)
        .setRandom(runtime.random)
        .setStore(store)
        .setStateMachine(ReplicatedStateMachine(state, database.receivedDirectory, ::stopAfterFailedApply))
        .apply {
            if (restored != null) {
                setRestoredState(restored)
            } else {
                setLocalEndpoint(NodeId(config.nodeId))
                setInitialGroupMembers(config.members.map(::NodeId))
            }
        }
        .build()

    private val dataSender = DataSender(state, config.maxDataPartBytes, runtime.transport::send, ::runAfterSeconds)

    private val dataReceiver = DataReceiver(
        state = state,
        directory = database.receivedDirectory,
        random = runtime.random,
        currentTerm = { node.term.term },
        send = runtime.transport::send,
        runAfterSeconds = ::runAfterSeconds,
        passOn = node::handle,
    )

    /** Set as soon as the replica starts to stop. Its data may be half replaced from then on. */
    @Volatile
    private var isStopping = false

    val appliedIndex: Long get() = state.appliedIndex

    val isRunning: Boolean get() = !RaftNodeStatus.isTerminal(node.status)

    fun start(): CompletableFuture<Unit> = node.start().thenApply { }

    /** Stops taking part in the cluster. The caller still owns the database and closes it afterwards. */
    fun stop(): CompletableFuture<Unit> = termination

    /** Starts once, because the executor takes no more tasks after its shutdown. */
    private val termination: CompletableFuture<Unit> by lazy {
        isStopping = true
        val released = CompletableFuture<Unit>()
        runtime.executor.execute {
            dataSender.close()
            dataReceiver.close()
            released.complete(Unit)
        }

        released.thenCompose { node.terminate() }.thenApply { }
    }

    fun receive(sender: String, message: ReplicaMessage) = when (message) {
        is ReplicaMessage.Raft -> receive(message.message)
        is ReplicaMessage.DataRequest -> runWhileActive { dataSender.onRequest(sender, message) }
        is ReplicaMessage.Data -> runWhileActive { dataReceiver.onData(sender, message) }
        is ReplicaMessage.DataExpired -> runWhileActive { dataReceiver.onExpired(sender, message) }
    }

    private fun receive(message: RaftMessage) {
        if (message is InstallSnapshotRequest && message.snapshotChunk != null) {
            runWhileActive { dataReceiver.onOffer(message) }
        } else {
            node.handle(message)
        }
    }

    private fun runWhileActive(task: () -> Unit) = runtime.executor.execute { ifActive(task) }

    private fun runAfterSeconds(seconds: Long, task: () -> Unit) =
        runtime.executor.schedule({ ifActive(task) }, seconds, TimeUnit.SECONDS)

    /**
     * Before the start finishes, a crash may have left the data half replaced. Once the replica has
     * stopped, its host may have closed the database.
     */
    private fun ifActive(task: () -> Unit) {
        if (isStopping || !isRunning || node.status == RaftNodeStatus.INITIAL) return

        try {
            task()
        } catch (failure: Exception) {
            logger.error("node {} could not send or receive data", config.nodeId, failure)
        }
    }

    override fun get(key: Bytes): CompletableFuture<Bytes?> = read("get", ReadOperation.Get(key))

    override fun scan(scan: Scan): CompletableFuture<ScanPage> = read("scan", ReadOperation.ReadPage(scan))

    override fun write(write: Write): CompletableFuture<WriteResult> {
        // The log keeps this write after the call returns, so it must not share the caller's lists.
        val owned = Write(write.mutations.toList(), write.conditions.toList())

        // A replica never runs again after it stops, so a write sent to a stopped one has no effect.
        val unexpected = if (isRunning) StoreException::OutcomeUnknown else StoreException::Unavailable

        return traced("write", unexpected) { node.replicate(LogOperation.ApplyWrite(owned)) }
    }

    private fun <T> read(name: String, operation: ReadOperation): CompletableFuture<T> =
        traced(name, StoreException::Unavailable) {
            node.query(operation, QueryPolicy.LINEARIZABLE, Optional.empty(), Optional.empty())
        }

    private fun stopAfterFailedApply(cause: Throwable) {
        logger.error("node {} is stopping because it could not apply a committed entry", config.nodeId, cause)
        isStopping = true
        node.terminate()
    }

    /**
     * Runs [call] in a span. It completes a new future rather than returning a dependent stage,
     * because a dependent stage would hand callers a [CompletionException] around the failure.
     */
    private fun <T> traced(
        name: String,
        unexpected: (Throwable) -> StoreException,
        call: () -> CompletableFuture<Ordered<T>>,
    ): CompletableFuture<T> {
        val span = tracer.spanBuilder("stoneforge.$name").setAttribute("stoneforge.node", config.nodeId).startSpan()
        val result = CompletableFuture<T>()

        call().whenComplete { ordered, cause ->
            val failure = cause?.toStoreException(unexpected)
            span.finish(failure)

            if (failure == null) result.complete(ordered.result) else result.completeExceptionally(failure)
        }

        return result
    }

    companion object {
        /** Creates the replica from what [database] holds. Call [start] to join the cluster. */
        fun open(config: ReplicaConfig, database: NodeDatabase, runtime: ReplicaRuntime): Replica {
            val store = RocksRaftStore(database)
            val restored = store.restore()
            restored?.requireMatches(config)

            val state = AppliedState(database)
            ReceivedFile.deleteOthers(database.receivedDirectory, keep = restored?.dataToInstall(state)?.fileName)
            logger.info(
                "opening replica {}, members={}, snapshotIndex={}, logEntries={}, appliedIndex={}",
                config.nodeId, config.members, restored?.snapshotEntry?.index ?: 0, restored?.logEntries?.size ?: 0, state.appliedIndex,
            )

            return Replica(config, state, database, store, restored, runtime)
        }
    }
}

private class RaftTransport(
    private val transport: ReplicaTransport,
    private val maxLogBatchBytes: Int,
    private val onStopped: () -> Unit,
) : Transport, RaftNodeLifecycleAware {

    override fun send(target: RaftEndpoint, message: RaftMessage) {
        val limited = if (message is AppendEntriesRequest) message.limitedTo(maxLogBatchBytes) else message
        transport.send(target.nodeId, ReplicaMessage.Raft(limited))
    }

    override fun isReachable(endpoint: RaftEndpoint): Boolean = true

    override fun onRaftNodeTerminate() = onStopped()
}

/** The received data that a crash kept this node from installing. MicroRaft installs it during the start. */
private fun RestoredRaftState.dataToInstall(state: AppliedState): SnapshotContent.ReceivedData? {
    val snapshot = snapshotEntry?.takeIf { it.index > state.appliedIndex } ?: return null
    val chunk = (snapshot.operation as List<*>).single() as SnapshotChunk

    return chunk.operation as? SnapshotContent.ReceivedData
}

/** Starting under another identity or member list could give one term two leaders. */
private fun RestoredRaftState.requireMatches(config: ReplicaConfig) {
    val storedId = localEndpointPersistentState.localEndpoint.nodeId
    check(storedId == config.nodeId) { "this data belongs to node $storedId, not ${config.nodeId}" }

    val storedMembers = initialGroupMembers.members.map { it.nodeId }.toSet()
    check(storedMembers == config.members) { "this data belongs to a cluster of $storedMembers, not ${config.members}" }
}

/**
 * MicroRaft reports "not leader" only for a call it never logged. A leader that steps down fails
 * its logged writes as indeterminate before a new leader can overwrite them.
 */
private fun Throwable.toStoreException(unexpected: (Throwable) -> StoreException): StoreException = when (this) {
    is NotLeaderException -> StoreException.NotLeader(leader?.nodeId, this)
    is CannotReplicateException -> StoreException.Unavailable(this)
    else -> unexpected(this)
}

private fun Span.finish(failure: Throwable?) {
    if (failure != null) {
        recordException(failure)
        setStatus(StatusCode.ERROR)
    }

    end()
}
