package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.KeyValueStore
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.network.NodeMessage
import com.dashbrains.stoneforge.raft.MembersPlan
import com.dashbrains.stoneforge.raft.MembersStep
import com.dashbrains.stoneforge.raft.PeerStream
import com.dashbrains.stoneforge.raft.RangeStore
import com.dashbrains.stoneforge.raft.Replica
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.raft.refusal
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.LocalRange
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.NodeIdentity
import com.dashbrains.stoneforge.storage.NodeList
import com.dashbrains.stoneforge.storage.RangeLeftException
import com.dashbrains.stoneforge.storage.RangeList
import com.dashbrains.stoneforge.storage.ReceivedFile
import com.dashbrains.stoneforge.storage.RemovedReplicas
import org.slf4j.LoggerFactory
import java.util.concurrent.CompletableFuture
import java.util.concurrent.RejectedExecutionException

private val logger = LoggerFactory.getLogger(NodeReplicas::class.java)

/**
 * Opens the replica of a range. When the range is cut, the replica passes the new ranges to `onRangesAdded`. It can ask
 * `holdersUpToEndOf` which nodes have reported a range with the same end.
 */
internal fun interface ReplicaOpener {
    fun open(range: KeyRange, onRangesAdded: (List<KeyRange>) -> Unit, holdersUpToEndOf: (KeyRange) -> Set<String>): Replica
}

/**
 * The replicas of one node, one for each range that it holds. They take part in the cluster together. If one
 * stops, for example because its storage failed, the others stop as well. A split adds a replica, and so does
 * a report that this node has become a member of another range. A report that a replica is no longer a member removes it.
 *
 * The internal range has its replica in [cluster], apart from the others, because it holds no keys of applications.
 */
internal class NodeReplicas private constructor(
    private val nodeId: String,
    private val database: NodeDatabase,
    ranges: List<KeyRange>,
    private val runtime: RangeRuntime,
    private val opener: ReplicaOpener,
) {

    /** Guards the change of [table] together with [isStopping]. */
    private val lock = Any()

    @Volatile
    var isStopping = false
        private set

    @Volatile
    private var table = ReplicaTable(ranges.map(::open))

    private val routing = RangeRouting(nodeId, runtime, replicas = { if (isStopping) emptyList() else table.everything }, onTick = ::followReports)
    val locations: RangeLocations get() = routing.locations
    private val missing = MissingReplicas(nodeId, locations) { RemovedReplicas.highestNumber(database, it) }
    private val removed = RemovedMembers(nodeId, locations, ::takeOut, ::stopAfterFailedDeletion)

    /** Sends each call to its range, wherever that is. A node that has just started may have to wait until it hears of the ranges elsewhere. */
    val store: KeyValueStore = RangedStore(runtime.nanoTime, routing.pending, ::rangeOf)

    /** Completes when no replica takes part in the cluster anymore, whether [stop] or a failure caused it. */
    val stopped = CompletableFuture<Unit>()

    /** In the order of their keys. */
    val ranges: List<KeyRange> get() = all.map(Replica::range)

    /** In the order of their keys, without the internal range. */
    val all: List<Replica> get() = table.replicas

    /** The replica of [KeyRange.CLUSTER], which holds the list of the nodes, if this node has one. */
    val cluster: Replica? get() = table.cluster

    /** A snapshot for upkeep. It includes ranges added by splits. */
    fun activeReplicas(): List<Replica> = if (isStopping) emptyList() else all

    init {
        table.everything.forEach(::stopAllAfter)
    }

    operator fun get(rangeId: Long): Replica = checkNotNull(table.find(rangeId)) { "node $nodeId has no range ${KeyRange.labelOf(rangeId)}" }

    /** A call goes to another node if the replica here cannot serve. The other one answers by itself and never passes the call on. */
    private fun rangeOf(key: Bytes): RangeStore? {
        val local = table.holderOf(key)
        if (local != null && local.canServe) return local

        return locations.rangeOf(key)?.let { routing.rangeAt(it.range) }
    }

    /** A strong read of the list of nodes, whichever nodes hold it. */
    fun readNodes(): CompletableFuture<NodeList> = inCluster({ it.readNodes() }) { routing.readNodes() }

    /** Changes the list of nodes, whichever nodes hold it. */
    fun writeNodes(write: Write): CompletableFuture<WriteResult> = inCluster({ it.write(write) }) { routing.rangeAt(KeyRange.CLUSTER).write(write) }

    /** Makes a call to the internal range [here], or [elsewhere] if this node has no replica of it or gives that up. */
    private fun <T> inCluster(here: (Replica) -> CompletableFuture<T>, elsewhere: () -> CompletableFuture<T>): CompletableFuture<T> {
        val own = cluster?.takeIf(Replica::canServe) ?: return elsewhere()
        val result = CompletableFuture<T>()

        here(own).whenComplete { value, failure ->
            when (failure) {
                null -> result.complete(value)
                is RangeLeftException -> elsewhere().whenComplete { other, cause -> if (cause == null) result.complete(other) else result.completeExceptionally(cause) }
                else -> result.completeExceptionally(failure)
            }
        }

        return result
    }

    /** Asks the leader of a range, on whichever node, to take one step of [plan]. */
    fun advance(rangeId: Long, plan: MembersPlan): CompletableFuture<MembersStep> =
        table.find(rangeId)?.takeIf(Replica::canServe)?.advance(plan) ?: routing.advance(rangeId, plan)

    /** Completes when every replica has recovered from what is on the disk. */
    fun start(): CompletableFuture<Unit> = allOf(table.everything.map(Replica::start)).thenApply { routing.start() }

    /** Stops taking part in the cluster. The caller still owns the database and closes it afterwards. */
    fun stop(): CompletableFuture<Unit> {
        val current = synchronized(lock) {
            isStopping = true
            table
        }

        // The routing executor begins no more deletions after its end. A replica can still have been added or taken out meanwhile.
        return allOf(current.everything.map(Replica::stop) + routing.close()).thenCompose { removed.awaitIdle() }.thenCompose {
            if (table !== current) stop() else CompletableFuture.completedFuture(Unit)
        }.thenApply {
            stopped.complete(Unit)
        }
    }

    /** Takes a message for this node as a whole, and calls [onHandled] once it is handled. */
    fun receive(sender: String, message: NodeMessage, onHandled: () -> Unit) = routing.receive(sender, message, onHandled)

    /**
     * Calls [onHandled] once the replica of the range has handled [message], or at once if there is
     * none. That is normal right after a split, until this node has applied it as well. A node that stops takes
     * no more messages, because it can do so after it learned that it must not vote anymore.
     */
    fun receive(sender: String, rangeId: Long, message: ReplicaMessage, onHandled: () -> Unit) {
        if (isStopping) return onHandled()
        if (message is ReplicaMessage.Call && routing.awaits(message)) return routing.receive(sender, rangeId, message, onHandled)

        val replica = table.find(rangeId)
        if (replica == null) {
            message.refusal()?.let { runtime.send(sender, rangeId, it) }
            return onHandled()
        }

        try {
            replica.receive(sender, message)
        } catch (_: RejectedExecutionException) {
            message.refusal()?.let { runtime.send(sender, rangeId, it) }
            return onHandled()
        }
        try {
            replica.afterEarlierTasks(onHandled)
        } catch (_: RejectedExecutionException) {
            // The request was already queued and may have taken effect.
            onHandled()
        }
    }

    fun connectionLost(stream: PeerStream) {
        routing.connectionLost(stream)
        if (!isStopping) table.everything.forEach { it.connectionLost(stream) }
    }

    /** Brings the replicas of this node in line with the members of the ranges. Runs on the routing executor. */
    private fun followReports() {
        if (isStopping) return

        removed.retire(table.everything)
        addMissing()
    }

    /** Creates the replicas of the ranges that this node has become a member of. Their leaders then send the data. */
    private fun addMissing() {
        // A replica leaves the table before its data is gone, so look at those on their way out first.
        val missing = missing.find { (removed.replicas + table.everything).map { LocalRange(it.range, it.id.number) } }
        if (missing.isEmpty()) return

        try {
            MissingReplicas.store(database, missing)
            add(missing.map(NewReplica::range))
        } catch (failure: Exception) {
            // Besides the write, the sync can fail. Nobody knows then what the disk holds.
            logger.error("node {} could not store a new range and stops", nodeId, failure)
            stop()
        }
    }

    private fun open(range: KeyRange): Replica = opener.open(range, ::add) { locations.holdersUpToEndOf(it) }

    /** Runs while the replica that was cut applies the split, so it must not wait for the new ones. */
    private fun add(ranges: List<KeyRange>) {
        val added = ranges.map(::open)

        // Before anyone can stop them, because a replica cannot start after its stop.
        for (replica in added) {
            replica.start().whenComplete { _, failure ->
                if (failure != null) {
                    logger.error("node {} could not start a new range and stops", nodeId, failure)
                    stop()
                }
            }
        }

        val isTooLate = synchronized(lock) {
            table += added
            isStopping
        }
        added.forEach(::stopAllAfter)
        if (isTooLate) added.forEach(Replica::stop)
    }

    private fun stopAllAfter(replica: Replica) {
        replica.stopped.thenRun { if (!replica.hasLeft) stop() }
    }

    private fun takeOut(replica: Replica): Boolean = synchronized(lock) {
        if (!isStopping) table -= replica

        !isStopping
    }

    private fun stopAfterFailedDeletion(failure: Throwable) {
        logger.error("node {} could not delete a range that it no longer keeps and stops", nodeId, failure)
        stop()
    }

    companion object {
        /** Opens every range that [database] holds. Fails if it belongs to another identity. A new database gets the ranges of [identity]. */
        fun open(identity: NodeIdentity, database: NodeDatabase, runtime: RangeRuntime, opener: ReplicaOpener): NodeReplicas {
            identity.claim(database)
            val ranges = (RangeList.read(database) + listOfNotNull(RangeList.find(database, KeyRange.CLUSTER.id))).map(LocalRange::range)
            ReceivedFile.deleteForeign(database.receivedDirectory, ranges)

            return NodeReplicas(identity.nodeId, database, ranges, runtime, opener)
        }

        private fun allOf(futures: List<CompletableFuture<Unit>>): CompletableFuture<Unit> =
            CompletableFuture.allOf(*futures.toTypedArray()).thenApply { }
    }
}
