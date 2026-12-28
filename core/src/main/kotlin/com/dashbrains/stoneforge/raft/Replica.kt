package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.ScanPage
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.range.RangeHolding
import com.dashbrains.stoneforge.storage.AppliedState
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.OutsideRangeException
import com.dashbrains.stoneforge.storage.ReceivedFile
import io.microraft.RaftNode
import io.microraft.RaftNodeStatus
import io.microraft.RaftRole
import io.microraft.model.log.SnapshotChunk
import io.microraft.model.message.InstallSnapshotRequest
import io.microraft.model.message.RaftMessage
import io.microraft.persistence.RestoredRaftState
import io.microraft.report.RaftNodeReport
import io.microraft.report.RaftNodeReport.RaftNodeReportReason
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.StatusCode
import org.slf4j.LoggerFactory
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

private val logger = LoggerFactory.getLogger(Replica::class.java)

/** The name that MicroRaft gives the Raft group of a range, also in its logs. */
internal fun raftGroupId(rangeId: Long): String = "range-${KeyRange.labelOf(rangeId)}"

/**
 * One node's copy of one range, kept in step with the other members through Raft. The caller must not
 * change the lists in a call later.
 */
internal class Replica private constructor(
    private val config: ReplicaConfig,
    private val state: AppliedState,
    database: NodeDatabase,
    store: RocksRaftStore,
    restored: RestoredRaftState,
    private val runtime: ReplicaRuntime,
) : RangeStore, ReplacementRange {

    /** Completes when the replica no longer takes part in the cluster, whether [stop] or a failure caused it. */
    val stopped = CompletableFuture<Unit>()

    private val tracer = runtime.openTelemetry.getTracer("com.dashbrains.stoneforge")

    private val node: RaftNode = RaftNode.newBuilder()
        .setGroupId(raftGroupId(config.range.id))
        .setConfig(config.raft)
        .setExecutor(runtime.executor)
        .setTransport(RaftTransport(runtime.transport, config.maxLogBatchBytes, onStopped = ::onStopped))
        .setClock(runtime.clock)
        .setRandom(runtime.random)
        .setStore(store)
        .setRaftNodeReportListener(::onReport)
        .setModelFactory(LogModelFactory())
        .setStateMachine(ReplicatedStateMachine(state, database.receivedDirectory, store::putFirstState, ::stopAfterFailedApply) { committedMembers })
        .setRestoredState(restored)
        .build()

    private val local = LocalRaft(node)
    private val membersChanges = MembersChanges(node, local, config, runtime.clock)
    private val router = CallRouter(
        config.nodeId, local, OwnData(state) { isServing && !isNew }, runtime.executor, runtime.random,
        runtime.transport::send, membersChanges::advance,
    )

    private val dataSender = DataSender(state, config.maxDataPartBytes, runtime.random, ::send, ::runAfterSeconds)

    private val dataReceiver = DataReceiver(
        nodeId = config.nodeId,
        state = state,
        directory = database.receivedDirectory,
        random = runtime.random,
        currentTerm = { node.term.term },
        send = ::send,
        runAfterSeconds = ::runAfterSeconds,
        passOn = node::handle,
        isNew = ::isNew,
    )

    /** Set as soon as the replica starts to stop. Its data may be half replaced from then on. */
    @Volatile
    private var isStopping = false

    /**
     * Whether the start has finished. Before that, MicroRaft may still have to install received data,
     * and a new transfer would delete it.
     */
    @Volatile
    private var hasStarted = false

    /** Whether this node's data may be read. That does not need Raft, so a range that a split has just created serves at once. */
    private val isServing: Boolean get() = !isStopping && isRunning

    /**
     * Whether this node joined the range later and has none of its data yet. Its empty database does
     * not mean that the keys are absent, so nobody may read it.
     */
    private val isNew: Boolean get() = state.appliedIndex == 0L && NodeId(config.nodeId) !in node.effectiveMembers.votingMembers

    override val range: KeyRange get() = state.range

    val appliedIndex: Long get() = state.appliedIndex

    fun holding(): RangeHolding? {
        if (!hasStarted || !isServing || isNew) return null

        val term = node.term
        val members = node.committedMembers
        // Read the applied index first. The end of the range can move before its index becomes visible.
        val index = state.appliedIndex

        return RangeHolding(range, index, members.toGroupMembers(), members.logIndex, term.leaderEndpoint?.nodeId, term.term)
    }

    /** The members as of the last entry that this node has applied. */
    val committedMembers: GroupMembers get() = node.committedMembers.toGroupMembers()

    /** The members as of the last entry in the log of this node. Raft uses these, although that entry can still be replaced. */
    val effectiveMembers: GroupMembers get() = node.effectiveMembers.toGroupMembers()

    /** Runs on the executor of the replica after the committed or effective members have changed. Set it before [start]. */
    @Volatile
    var onMembersChanged: () -> Unit = {}

    /** The log indexes of the committed and the effective members when [onMembersChanged] last ran. */
    private var reportedMembers = node.committedMembers.logIndex to node.effectiveMembers.logIndex

    val isRunning: Boolean get() = !RaftNodeStatus.isTerminal(node.status)

    val leaderId: String? get() = local.leaderId

    /** Whether this node believes that it leads the range. Another one can have taken over already. */
    val isLeading: Boolean get() = hasStarted && isServing && leaderId == config.nodeId

    /** Whether this node leads and [target] could take over soon. */
    private fun canTransferLeadershipTo(target: String): CompletableFuture<Boolean> =
        node.report.thenApply { isServing && it.result.canTransferLeadershipTo(NodeId(target), runtime.clock.millis()) }

    /**
     * Hands the range to [target]. The result is `false`, and nothing has happened, if the target is
     * not ready. Writes of this range wait until the target leads or the transfer fails.
     */
    fun transferLeadershipTo(target: String): CompletableFuture<Boolean> = canTransferLeadershipTo(target).thenCompose { isReady ->
        if (isReady) node.transferLeadership(NodeId(target)).thenApply { true } else CompletableFuture.completedFuture(false)
    }

    fun start(): CompletableFuture<Unit> = node.start().thenApply { hasStarted = true }

    /** Stops taking part in the cluster. The caller still owns the database and closes it afterwards. */
    fun stop(): CompletableFuture<Unit> = termination

    /** Starts once, because the executor takes no more tasks after its shutdown. */
    private val termination: CompletableFuture<Unit> by lazy {
        isStopping = true
        val released = CompletableFuture<Unit>()
        runtime.executor.execute {
            try {
                dataSender.close()
                dataReceiver.close()
            } catch (failure: Exception) {
                logger.error("node {} could not clean up the data transfers of range {}", config.nodeId, config.range.label, failure)
            }
            released.complete(Unit)
        }

        released.thenCompose { node.terminate() }.thenApply { }
    }

    fun receive(sender: String, message: ReplicaMessage) = when (message) {
        is ReplicaMessage.Raft -> receive(message.message)
        is ReplicaMessage.DataRequest -> runWhileActive { dataSender.onRequest(sender, message) }
        is ReplicaMessage.Data -> runWhileActive { dataReceiver.onData(sender, message) }
        is ReplicaMessage.DataExpired -> runWhileActive { dataReceiver.onExpired(sender, message) }
        is ReplicaMessage.Call -> runtime.executor.execute {
            if (!hasStarted || !isServing) {
                message.refusal()?.let { send(sender, it) }
            } else if (message is ReplicaMessage.ReadRequest) {
                serveRead(this, message) { send(sender, it) }
            } else {
                ifActive { router.receive(sender, message) }
            }
        }
        is ReplicaMessage.Holdings, is ReplicaMessage.HoldingsAck -> Unit
    }

    fun connectionLost(stream: PeerStream) {
        try {
            runWhileActive { router.connectionLost(stream) }
        } catch (_: RejectedExecutionException) {
            // Shutdown already ends the calls that still wait.
        }
    }

    /** Runs [task] after everything that the replica had to do before, such as handling the messages it received. */
    fun afterEarlierTasks(task: () -> Unit) = runtime.executor.execute(task)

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

    /** Once the replica has stopped, its host may have closed the database. */
    private fun ifActive(task: () -> Unit) {
        if (!hasStarted || !isServing) return

        try {
            task()
        } catch (failure: Exception) {
            logger.error("node {} could not handle a message for range {}", config.nodeId, config.range.label, failure)
        }
    }

    override fun get(key: Bytes, consistency: Consistency, time: CallTime): CompletableFuture<Bytes?> =
        traced("get", consistency) { router.read(consistency, time) { it.get(key) } }

    override fun getMany(keys: List<Bytes>, consistency: Consistency, time: CallTime): CompletableFuture<List<Bytes?>> =
        traced("getMany", consistency) { router.read(consistency, time) { it.getMany(keys) } }

    override fun scan(scan: Scan, consistency: Consistency, time: CallTime): CompletableFuture<ScanPage> =
        traced("scan", consistency) { router.read(consistency, time) { it.scan(scan) } }

    override fun write(write: Write, time: CallTime): CompletableFuture<WriteResult> =
        traced("write") { router.change(LogOperation.ApplyWrite(write), time) }

    /** The ID of the new range is random, so that no node has to hand them out. */
    override fun split(key: Bytes, time: CallTime): CompletableFuture<Unit> =
        traced("split", finish = { }) { router.change(LogOperation.Split(key, newRangeId = runtime.random.nextLong()), time) }

    /**
     * Asks the leader to take one step of [replacement] and returns the step once it is committed.
     * The caller can repeat this after any [StoreException].
     */
    override fun advance(replacement: Replacement): CompletableFuture<ReplacementStep> =
        router.advance(replacement, membersIndex = node.committedMembers.logIndex, CallTime())

    override fun catchUp(): CompletableFuture<Unit> =
        router.read(Consistency.STRONG, CallTime()) { }

    /** The data transfer asks again for whatever gets no answer. */
    private fun send(target: String, message: ReplicaMessage) {
        runtime.transport.send(target, message)
    }

    private fun onStopped() {
        router.close()
        stopped.complete(Unit)
    }

    /** MicroRaft also reports a change of the status whenever it commits a change of the members. */
    private fun onReport(report: RaftNodeReport) {
        if (report.reason == RaftNodeReportReason.ROLE_CHANGE) logLeadership(report)

        val members = report.committedMembers.logIndex to report.effectiveMembers.logIndex
        if (members != reportedMembers) {
            reportedMembers = members
            onMembersChanged()
        }
    }

    private fun logLeadership(report: RaftNodeReport) {
        if (report.role != RaftRole.LEADER) return

        logger.info("node {} leads range {} in term {}", config.nodeId, config.range.label, report.term.term)
    }

    private fun stopAfterFailedApply(cause: Throwable) {
        logger.error("node {} is stopping because it could not apply a committed entry of range {}", config.nodeId, config.range.label, cause)
        isStopping = true
        node.terminate()
    }

    /**
     * Runs [call] in a span. It completes a new future rather than returning a dependent stage,
     * because a dependent stage would hand callers a [CompletionException] around the failure.
     */
    private fun <T> traced(name: String, consistency: Consistency? = null, call: () -> CompletableFuture<T>): CompletableFuture<T> =
        traced(name, consistency, finish = { it }, call)

    private fun <T, R> traced(name: String, consistency: Consistency? = null, finish: (T) -> R, call: () -> CompletableFuture<T>): CompletableFuture<R> {
        val span = tracer.spanBuilder("stoneforge.$name")
            .setAttribute("stoneforge.node", config.nodeId)
            .setAttribute("stoneforge.range", config.range.label)
            .startSpan()
        consistency?.let { span.setAttribute("stoneforge.consistency", it.name.lowercase()) }
        val result = CompletableFuture<R>()

        call().whenComplete { value, failure ->
            span.finish(failure)

            if (failure == null) result.complete(finish(value)) else result.completeExceptionally(failure)
        }

        return result
    }

    companion object {
        /**
         * Creates the replica from what [database] holds. Call [start] to join the cluster. When the
         * range is cut, [onRangesAdded] must open the new ranges. See [AppliedState].
         */
        fun open(
            config: ReplicaConfig,
            database: NodeDatabase,
            runtime: ReplicaRuntime,
            onRangesAdded: (List<KeyRange>) -> Unit = {},
        ): Replica {
            val store = RocksRaftStore(database, config.range, config.nodeId, config.founders)
            val restored = store.restore()
            val state = AppliedState(database, config.range, onRangesAdded)

            ReceivedFile.deleteOthers(database.receivedDirectory, config.range, keep = restored.dataToInstall(state)?.fileNames.orEmpty())
            logger.info(
                "opening range {} on {}, voting={}, snapshotIndex={}, logEntries={}, appliedIndex={}",
                config.range.label, config.nodeId, restored.localEndpointPersistentState.isVoting, restored.snapshotEntry?.index ?: 0, restored.logEntries.size, state.appliedIndex,
            )

            return Replica(config, state, database, store, restored, runtime)
        }
    }
}

/** The received data that a crash kept this node from installing. MicroRaft installs it during the start. */
private fun RestoredRaftState.dataToInstall(state: AppliedState): SnapshotContent.ReceivedData? {
    val snapshot = snapshotEntry?.takeIf { it.index > state.appliedIndex } ?: return null
    val chunk = (snapshot.operation as List<*>).single() as SnapshotChunk

    return chunk.operation as? SnapshotContent.ReceivedData
}

private fun Span.finish(failure: Throwable?) {
    // A call that moves on to another range has a span there.
    if (failure != null && failure !is OutsideRangeException) {
        recordException(failure)
        setStatus(StatusCode.ERROR)
    }

    end()
}
