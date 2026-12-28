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
import com.dashbrains.stoneforge.storage.NodeList
import com.dashbrains.stoneforge.storage.NodeRecords
import com.dashbrains.stoneforge.storage.RangeLeftException
import com.dashbrains.stoneforge.storage.RangeList
import com.dashbrains.stoneforge.storage.ReceivedFile
import com.dashbrains.stoneforge.storage.RemovedReplicas
import io.microraft.RaftNode
import io.microraft.RaftNodeStatus
import io.microraft.RaftRole
import io.microraft.model.log.SnapshotChunk
import io.microraft.model.message.AppendEntriesRequest
import io.microraft.model.message.InstallSnapshotRequest
import io.microraft.model.message.RaftMessage
import io.microraft.persistence.RestoredRaftState
import io.microraft.report.RaftNodeReport
import io.microraft.report.RaftNodeReport.RaftNodeReportReason
import org.rocksdb.WriteBatch
import org.slf4j.LoggerFactory
import java.util.Random
import java.util.concurrent.CompletableFuture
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
    /** Which replica of the range this is. No other one on this node or elsewhere ever has the same ID. */
    val id: ReplicaId,
    private val state: AppliedState,
    private val database: NodeDatabase,
    private val store: RocksRaftStore,
    restored: RestoredRaftState,
    private val runtime: ReplicaRuntime,
) : RangeStore {

    /** Completes when the replica no longer takes part in the cluster, whether [stop] or a failure caused it. */
    val stopped = CompletableFuture<Unit>()

    private val spans = CallSpans(runtime.openTelemetry, config.nodeId, config.range)

    private val stateMachine = ReplicatedStateMachine(state, database.receivedDirectory, store, ::stopAfterFailedApply) { committedMembers }

    private val node: RaftNode = RaftNode.newBuilder()
        .setGroupId(raftGroupId(config.range.id))
        .setConfig(config.raft)
        .setExecutor(runtime.executor)
        .setTransport(RaftTransport(runtime.transport, config.maxLogBatchBytes, mayElect = { !state.awaitsData }, onStopped = ::onStopped))
        .setClock(runtime.clock)
        .setRandom(runtime.random)
        .setStore(store)
        .setRaftNodeReportListener(::logLeadership)
        .setModelFactory(LogModelFactory())
        .setStateMachine(stateMachine)
        .setRestoredState(restored)
        .build()

    private val local = LocalRaft(node)
    private val membersChanges = MembersChanges(node, local, config, runtime.clock, { state.range }, runtime.holdersUpToEndOf)
    private val router = CallRouter(
        config.nodeId, local, OwnData(state, ::refusal), runtime.executor, runtime.random,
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
        install = ::installFirst,
    )

    /** The last message of the leader that came before the first data. Only the executor uses it. */
    private var heldMessage: RaftMessage? = null

    /** Set as soon as the replica starts to stop. Its data may be half replaced from then on. */
    @Volatile
    private var isStopping = false

    /** Set once this node gives up the replica, because it is no longer a member. */
    @Volatile
    private var isLeaving = false

    /** Whether the replica stopped because this node gave it up, and not because of a failure. */
    @Volatile
    var hasLeft = false
        private set

    /**
     * Whether the start has finished. Before that, MicroRaft may still have to install received data,
     * and a new transfer would delete it.
     */
    @Volatile
    var hasStarted = false
        private set

    /** Whether this node's data may be read. That does not need Raft, so a range that a split has just created serves at once. */
    private val isServing: Boolean get() = !isStopping && isRunning

    /** Whether this replica takes calls. Otherwise another node has to answer them. A replica without data cannot know which keys are absent. */
    val canServe: Boolean get() = isServing && !isLeaving && !state.awaitsData

    private fun refusal(): RuntimeException? = when {
        canServe -> null
        isLeaving -> RangeLeftException()
        else -> StoreException.Unavailable()
    }

    override val range: KeyRange get() = state.range

    val appliedIndex: Long get() = state.appliedIndex

    /** What the other nodes hear of this replica, or `null` while it cannot answer their calls. */
    fun holding(): RangeHolding? {
        if (!hasStarted || !canServe) return null

        val term = node.term
        val members = node.committedMembers

        return RangeHolding(range, firstMembers, members.toGroupMembers(), members.logIndex, term.leaderEndpoint?.nodeId, term.term)
    }

    /** The members before the first entry of the log. */
    private val firstMembers = restored.initialGroupMembers.toGroupMembers()

    /** The members as of the last entry that this node has applied. */
    val committedMembers: GroupMembers get() = node.committedMembers.toGroupMembers()

    /** The members as of the last entry in the log of this node. Raft uses these, although that entry can still be replaced. */
    val effectiveMembers: GroupMembers get() = node.effectiveMembers.toGroupMembers()

    val isRunning: Boolean get() = !RaftNodeStatus.isTerminal(node.status)

    val leaderId: String? get() = local.leaderId

    /** Whether this node believes that it leads the range. Another one can have taken over already. */
    val isLeading: Boolean get() = hasStarted && canServe && leaderId == config.nodeId

    /** Whether this node leads and [target] could take over soon. */
    private fun canTransferLeadershipTo(target: String): CompletableFuture<Boolean> =
        node.report.thenApply { report ->
            val member = report.result.committedMembers.toGroupMembers().replicaOf(target)
            isServing && member != null && report.result.canTransferLeadershipTo(member, runtime.clock.millis())
        }

    /**
     * Hands the range to [target]. The result is `false`, and nothing has happened, if the target is
     * not ready. Writes of this range wait until the target leads or the transfer fails.
     */
    fun transferLeadershipTo(target: String): CompletableFuture<Boolean> = canTransferLeadershipTo(target).thenCompose { isReady ->
        val member = committedMembers.replicaOf(target)
        if (isReady && member != null) node.transferLeadership(member).thenApply { true } else CompletableFuture.completedFuture(false)
    }

    fun start(): CompletableFuture<Unit> = node.start().thenApply { hasStarted = true }

    /** Stops taking part in the cluster. The caller still owns the database and closes it afterwards. */
    fun stop(): CompletableFuture<Unit> = termination

    /**
     * Prepares to delete this replica. It takes no calls from now on, and those that wait go on elsewhere. The result completes when
     * no change waits for its answer anymore, which takes no longer than a call. Then [stop] it.
     */
    fun leave(): CompletableFuture<Unit> {
        isLeaving = true

        return CompletableFuture.supplyAsync(router::leave, runtime.executor::execute).thenCompose { it }
    }

    /**
     * Deletes everything that this node stores about the range after [stop], and leaves a note that keeps this replica from
     * coming back. A crash leaves either all of it or only the note. It fails if the database does.
     */
    fun delete(): CompletableFuture<Unit> = CompletableFuture.supplyAsync({
        try {
            database.exclusively(range) { deleteStoredState() }
            // Only now, because a snapshot record can name a file that the next start would need.
            ReceivedFile.deleteOthers(database.receivedDirectory, range, keep = emptySet())
        } finally {
            runtime.release()
        }
    }, runtime.executor::execute)

    private fun deleteStoredState() {
        WriteBatch().use { batch ->
            state.delete(batch)
            store.delete(batch)
            RemovedReplicas.put(batch, database, range.id, id.number)
            database.write(batch)
        }
        database.sync()
    }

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
            hasLeft = isLeaving && isRunning
            released.complete(Unit)
        }

        released.thenCompose { node.terminate() }.thenApply { }
    }

    fun receive(sender: String, message: ReplicaMessage) = when (message) {
        // Raft counts what a replica has confirmed. This one cannot answer for an earlier or a later one of this node.
        is ReplicaMessage.Raft -> if (message.receiver == id.number) receive(message.message) else Unit
        is ReplicaMessage.DataRequest -> runWhileActive { dataSender.onRequest(sender, message) }
        is ReplicaMessage.Data -> runWhileActive { dataReceiver.onData(sender, message) }
        is ReplicaMessage.DataExpired -> runWhileActive { dataReceiver.onExpired(sender, message) }
        is ReplicaMessage.Call -> runtime.executor.execute {
            // An answer still ends the call that waits for it.
            val refusal = if (hasStarted && canServe) null else message.refusal()

            when {
                refusal != null -> send(sender, refusal)
                message is ReplicaMessage.ReadRequest -> serveRead(this, message) { send(sender, it) }
                else -> ifActive { router.receive(sender, message) }
            }
        }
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
        val isFromLeader = message is AppendEntriesRequest || message is InstallSnapshotRequest

        when {
            // MicroRaft must not start with a log that this node cannot apply. See DataReceiver.fetchFirst.
            isFromLeader && state.awaitsData -> runWhileActive {
                if (!state.awaitsData) return@runWhileActive receive(message)

                heldMessage = message
                dataReceiver.fetchFirst(message.sender.nodeId)
            }
            message is InstallSnapshotRequest && message.snapshotChunk != null -> runWhileActive { dataReceiver.onOffer(message) }
            else -> node.handle(message)
        }
    }

    /** The leader waits longer each time that nobody answers. The answer to its last message ends that wait. */
    private fun installFirst(data: FirstData) {
        stateMachine.installFirst(data)

        heldMessage?.let(::receive)
        heldMessage = null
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
        spans.traced("get", consistency) { router.read(consistency, time) { it.get(key) } }

    override fun getMany(keys: List<Bytes>, consistency: Consistency, time: CallTime): CompletableFuture<List<Bytes?>> =
        spans.traced("getMany", consistency) { router.read(consistency, time) { it.getMany(keys) } }

    override fun scan(scan: Scan, consistency: Consistency, time: CallTime): CompletableFuture<ScanPage> =
        spans.traced("scan", consistency) { router.read(consistency, time) { it.scan(scan) } }

    override fun write(write: Write, time: CallTime): CompletableFuture<WriteResult> =
        spans.traced("write") { router.change(LogOperation.ApplyWrite(write), time) }

    override fun split(key: Bytes, time: CallTime): CompletableFuture<Unit> {
        return spans.traced("split", finish = { }) { router.change(LogOperation.Split(key, newRangeId(runtime.random)), time) }
    }

    /**
     * Asks the leader to take one step of [plan] and returns the step once it is committed.
     * The caller can repeat this after any [StoreException].
     */
    fun advance(plan: MembersPlan): CompletableFuture<MembersStep> =
        router.advance(plan, membersIndex = node.committedMembers.logIndex, CallTime())

    /** A strong read of the range as a whole. No change of the data runs during the [operation]. */
    fun <T> readState(operation: (AppliedState) -> T): CompletableFuture<T> = router.read(Consistency.STRONG, CallTime(), operation)

    /** A strong read of the list of nodes. Only [KeyRange.CLUSTER] has it. */
    fun readNodes(time: CallTime = CallTime()): CompletableFuture<NodeList> =
        if (config.range.isCluster) router.read(Consistency.STRONG, time, NodeRecords::read) else CompletableFuture.failedFuture(StoreException.Unavailable())

    /** Makes a [change] if this node leads, and fails otherwise. The answer can come on another thread. */
    fun changeHere(change: LogOperation.Change): CompletableFuture<ChangeResult> = local.replicate(change)

    /** The data transfer asks again for whatever gets no answer. */
    private fun send(target: String, message: ReplicaMessage) {
        runtime.transport.send(target, message)
    }

    private fun onStopped() {
        router.close()
        stopped.complete(Unit)
    }

    private fun logLeadership(report: RaftNodeReport) {
        if (report.reason != RaftNodeReportReason.ROLE_CHANGE || report.role != RaftRole.LEADER) return

        logger.info("node {} leads range {} in term {}", config.nodeId, config.range.label, report.term.term)
    }

    private fun stopAfterFailedApply(cause: Throwable) {
        logger.error("node {} is stopping because it could not apply a committed entry of range {}", config.nodeId, config.range.label, cause)
        isStopping = true
        node.terminate()
    }

    companion object {
        /**
         * Creates the replica from what [database] holds. Call [start] to join the cluster. When the
         * range is cut, [onRangesAdded] must open the new ranges. See [AppliedState]. [onDataChanged] also runs
         * here if the range holds data already, because a crash can have kept it from running for the last change.
         */
        fun open(
            config: ReplicaConfig,
            database: NodeDatabase,
            runtime: ReplicaRuntime,
            onRangesAdded: (List<KeyRange>) -> Unit = {},
            onDataChanged: (AppliedState) -> Unit = {},
        ): Replica {
            val id = ReplicaId(config.nodeId, RangeList.find(database, config.range.id)?.number ?: 0)
            val store = RocksRaftStore(database, config.range, id, config.founders)
            val restored = store.restore()
            val state = AppliedState(database, config.range, onRangesAdded, onDataChanged)
            if (state.hasData && state.appliedIndex > 0) onDataChanged(state)

            ReceivedFile.deleteOthers(database.receivedDirectory, config.range, keep = restored.dataToInstall(state)?.fileNames.orEmpty())
            logger.info(
                "opening range {} on {}, awaitsData={}, voting={}, snapshotIndex={}, logEntries={}, appliedIndex={}",
                config.range.label, id, state.awaitsData, restored.localEndpointPersistentState.isVoting, restored.snapshotEntry?.index ?: 0, restored.logEntries.size, state.appliedIndex,
            )

            return Replica(config, id, state, database, store, restored, runtime)
        }
    }
}

/** The ID of a range that a split creates is random, so that no node has to hand them out. It must not be that of [KeyRange.CLUSTER]. */
internal fun newRangeId(random: Random): Long = generateSequence(random::nextLong).first { it != KeyRange.CLUSTER.id }

/** The received data that a crash kept this node from installing. MicroRaft installs it during the start. */
private fun RestoredRaftState.dataToInstall(state: AppliedState): SnapshotContent.ReceivedData? {
    val snapshot = snapshotEntry?.takeIf { it.index > state.appliedIndex } ?: return null
    val chunk = (snapshot.operation as List<*>).single() as SnapshotChunk

    return chunk.operation as? SnapshotContent.ReceivedData
}
