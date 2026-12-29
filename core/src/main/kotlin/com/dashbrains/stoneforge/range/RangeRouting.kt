package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.network.NodeMessage
import com.dashbrains.stoneforge.raft.CallTime
import com.dashbrains.stoneforge.raft.ChangeResult
import com.dashbrains.stoneforge.raft.LeaderCalls
import com.dashbrains.stoneforge.raft.LogOperation
import com.dashbrains.stoneforge.raft.MembersPlan
import com.dashbrains.stoneforge.raft.MembersStep
import com.dashbrains.stoneforge.raft.PeerStream
import com.dashbrains.stoneforge.raft.PendingCalls
import com.dashbrains.stoneforge.raft.RangeRead
import com.dashbrains.stoneforge.raft.RangeReadResult
import com.dashbrains.stoneforge.raft.Replica
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.raft.TICK_MILLIS
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeList
import io.microraft.executor.RaftNodeExecutor
import java.util.Random
import java.util.concurrent.CompletableFuture
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/** What the host of a node supplies for everything that concerns more than one of its ranges. */
internal class RangeRuntime(
    /** Runs one task at a time. Nothing that takes long may run on it, because it serves the calls for ranges elsewhere. */
    val executor: RaftNodeExecutor,
    /** A clock that never steps back, for the time that a call has left. */
    val nanoTime: () -> Long,
    val random: Random,
    /** The streams that other nodes have accepted, by node. This is every node of the cluster that answers. */
    val streams: () -> Map<String, PeerStream> = { emptyMap() },
    /** Sends a message for the replica of a range on another node. */
    val send: (target: String, rangeId: Long, message: ReplicaMessage) -> PeerStream? = { _, _, _ -> null },
    /** Sends a message for another node as a whole. */
    val sendToNode: (target: String, message: NodeMessage) -> PeerStream? = { _, _ -> null },
    /** Returns about how many bytes a range takes on this node, or `null` before that is known. It must not read the database. */
    val sizeOf: (KeyRange) -> Long? = { null },
)

/** Knows where the ranges of the cluster are, and makes the calls for those that have no local replica. */
internal class RangeRouting(
    nodeId: String,
    private val runtime: RangeRuntime,
    /** The replicas of this node, with that of the internal range. */
    private val replicas: () -> List<Replica>,
    /** Runs after each report of the own ranges, on the routing executor. */
    private val onTick: () -> Unit,
) {
    val locations = RangeLocations()

    val pending = PendingCalls(runtime.executor)
    private val changes = LeaderCalls(nodeId, pending, runtime.random, runtime.send)
    private val reads = RemoteReads(nodeId, locations, pending, runtime.random, runtime.send)
    private val advertisements = RangeAdvertisements(nodeId, runtime.random.nextLong(), locations, runtime.streams, runtime.sendToNode)

    @Volatile
    private var closed = false

    fun start() {
        execute(::tick)
    }

    /** Completes once nothing that began before, such as [onTick], runs anymore. */
    fun close(): CompletableFuture<Unit> {
        closed = true
        val finished = CompletableFuture<Unit>()
        executeAnd({ finished.complete(Unit) }, pending::close)

        return finished
    }

    private fun tick() {
        if (closed) return

        try {
            advertisements.publish(replicas().mapNotNull(Replica::holding).map { it.copy(sizeBytes = runtime.sizeOf(it.range)) })
            onTick()
        } finally {
            runtime.executor.schedule(::tick, TICK_MILLIS, TimeUnit.MILLISECONDS)
        }
    }

    fun rangeAt(range: KeyRange): RemoteRange = RemoteRange(range, changes, reads, pending, runtime.random, leaderOf = { leaderOf(range.id) }, ::changeHere)

    /**
     * Returns the leader once it has reported the range itself. Others can name it before it has a connection to this
     * node. Its answer to a change would then get lost.
     */
    private fun leaderOf(rangeId: Long): String? = locations[rangeId]?.leader?.takeIf { it in locations.holdersOf(rangeId) }

    fun readNodes(): CompletableFuture<NodeList> =
        reads.read(KeyRange.CLUSTER.id, RangeRead.Nodes, Consistency.STRONG, CallTime()) { (it as RangeReadResult.Nodes).list }

    /** Asks the leader of a range to take one step of [plan]. See [Replica.advance]. */
    fun advance(rangeId: Long, plan: MembersPlan): CompletableFuture<MembersStep> = pending.start(RemoteStep(rangeId, plan))

    /** Calls [onHandled] once the [message] is handled, so that the sender waits while this node is behind. */
    fun receive(sender: String, message: NodeMessage, onHandled: () -> Unit) = executeAnd(onHandled) {
        when (message) {
            is NodeMessage.Holdings -> advertisements.receive(sender, message)
            is NodeMessage.HoldingsAck -> advertisements.acknowledge(sender, message)
            is NodeMessage.Nodes -> Unit
        }
    }

    /**
     * Whether an answer belongs to a call that this class made. The replica of the range would not know the call, and it
     * can exist by now although it did not when the call began. Any thread may ask, so that the answers for
     * the calls of replicas need no task here.
     */
    fun awaits(message: ReplicaMessage): Boolean = when (message) {
        is ReplicaMessage.ReadAnswer, is ReplicaMessage.ReadMoved -> reads.awaits(message.callId)
        is ReplicaMessage.ChangeAnswer, is ReplicaMessage.MembersAnswer -> changes.awaits(message.callId)
        is ReplicaMessage.CallFailed -> changes.awaits(message.callId) || reads.awaits(message.callId)
        else -> false
    }

    /** Takes an answer that this class [awaits]. */
    fun receive(sender: String, rangeId: Long, message: ReplicaMessage.Call, onHandled: () -> Unit) = executeAnd(onHandled) {
        if (!changes.receive(sender, rangeId, message)) reads.receive(sender, rangeId, message)
    }

    fun connectionLost(stream: PeerStream) {
        execute {
            changes.connectionLost(stream)
            reads.connectionLost(stream)
        }
    }

    /** This node can have become the leader since the call began. */
    private fun changeHere(rangeId: Long, change: LogOperation.Change): CompletableFuture<ChangeResult> {
        val replica = replicas().find { it.range.id == rangeId && it.canServe } ?: return CompletableFuture.failedFuture(StoreException.Unavailable())
        val result = CompletableFuture<ChangeResult>()
        replica.changeHere(change).whenComplete { answer, failure ->
            execute { if (failure == null) result.complete(answer) else result.completeExceptionally(failure) }
        }

        return result
    }

    /** Calls [onEnd] after the [task], or at once if the executor takes no more tasks. */
    private fun executeAnd(onEnd: () -> Unit, task: () -> Unit) {
        val isAccepted = execute {
            try {
                task()
            } finally {
                onEnd()
            }
        }

        if (!isAccepted) onEnd()
    }

    private fun execute(task: () -> Unit): Boolean = try {
        runtime.executor.execute(task)
        true
    } catch (_: RejectedExecutionException) {
        false
    }

    private inner class RemoteStep(rangeId: Long, private val plan: MembersPlan) :
        LeaderCalls.LeaderCall<MembersStep, MembersStep>(changes, CallTime(), rangeId, { leaderOf(rangeId) }) {

        /** Taken once, so that a request which waits for a leader cannot act on members that the caller has not seen. */
        private val membersIndex = locations[rangeId]?.membersIndex ?: 0

        override fun decode(answer: ReplicaMessage.Call) = (answer as? ReplicaMessage.MembersAnswer)?.step

        override fun request(id: Long) = ReplicaMessage.MembersRequest(id, plan, membersIndex)

        override fun accept(answer: MembersStep) = finish(answer)
    }
}
