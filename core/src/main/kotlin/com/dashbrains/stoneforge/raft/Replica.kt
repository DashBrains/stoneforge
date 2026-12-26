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
import io.microraft.Ordered
import io.microraft.QueryPolicy
import io.microraft.RaftConfig
import io.microraft.RaftNode
import io.microraft.exception.CannotReplicateException
import io.microraft.exception.NotLeaderException
import io.microraft.executor.RaftNodeExecutor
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

private val logger = LoggerFactory.getLogger(Replica::class.java)

internal data class ReplicaConfig(
    val nodeId: String,
    val members: Set<String>,
    val raft: RaftConfig = RaftConfig.DEFAULT_RAFT_CONFIG,
) {
    init {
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
    val transport: Transport,
    val clock: Clock,
    val random: Random,
    val openTelemetry: OpenTelemetry = OpenTelemetry.noop(),
)

/** One node's copy of the store, kept in step with the other members through Raft. */
internal class Replica private constructor(
    private val config: ReplicaConfig,
    private val state: AppliedState,
    store: RocksRaftStore,
    restored: RestoredRaftState?,
    runtime: ReplicaRuntime,
) : KeyValueStore {

    private val tracer = runtime.openTelemetry.getTracer("com.dashbrains.stoneforge")

    private val node: RaftNode = RaftNode.newBuilder()
        .setGroupId("stoneforge")
        .setConfig(config.raft)
        .setExecutor(runtime.executor)
        .setTransport(runtime.transport)
        .setClock(runtime.clock)
        .setRandom(runtime.random)
        .setStore(store)
        .setStateMachine(ReplicatedStateMachine(state, ::stopAfterFailedApply))
        .apply {
            if (restored != null) {
                setRestoredState(restored)
            } else {
                setLocalEndpoint(NodeId(config.nodeId))
                setInitialGroupMembers(config.members.map(::NodeId))
            }
        }
        .build()

    val appliedIndex: Long get() = state.appliedIndex

    val isRunning: Boolean get() = !io.microraft.RaftNodeStatus.isTerminal(node.status)

    fun start(): CompletableFuture<Unit> = node.start().thenApply { }

    /** Stops taking part in the cluster. The caller still owns the database and closes it afterwards. */
    fun stop(): CompletableFuture<Unit> = node.terminate().thenApply { }

    fun receive(message: RaftMessage) = node.handle(message)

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
            logger.info(
                "opening replica {}, members={}, logEntries={}, appliedIndex={}",
                config.nodeId, config.members, restored?.logEntries?.size ?: 0, state.appliedIndex,
            )

            return Replica(config, state, store, restored, runtime)
        }
    }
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
