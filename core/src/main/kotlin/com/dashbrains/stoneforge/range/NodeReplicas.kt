package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.KeyValueStore
import com.dashbrains.stoneforge.raft.PeerStream
import com.dashbrains.stoneforge.raft.Replica
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.NodeIdentity
import com.dashbrains.stoneforge.storage.RangeList
import org.slf4j.LoggerFactory
import java.net.InetSocketAddress
import java.util.TreeMap
import java.util.concurrent.CompletableFuture

private val logger = LoggerFactory.getLogger(NodeReplicas::class.java)

/** Opens the replica of a range. When the range is cut, the replica passes the new ranges to [onRangesAdded]. */
internal fun interface ReplicaOpener {
    fun open(range: KeyRange, onRangesAdded: (List<KeyRange>) -> Unit): Replica
}

/**
 * The replicas of all ranges on one node. They take part in the cluster together. If one stops, for
 * example because its storage failed, the others stop as well. A split adds a replica.
 */
internal class NodeReplicas private constructor(identity: NodeIdentity, ranges: List<KeyRange>, private val opener: ReplicaOpener) {

    private val nodeId = identity.nodeId

    /** Guards the change of [table] together with [isStopping]. */
    private val lock = Any()

    @Volatile
    var isStopping = false
        private set

    @Volatile
    private var table = ReplicaTable(ranges.map { opener.open(it, ::add) })

    private val members = RangeMembers(identity) { table.replicas }

    /** Sends each call to its range. */
    val store: KeyValueStore = RangedStore { key -> table.holderOf(key) }

    /** Completes when no replica takes part in the cluster anymore, whether [stop] or a failure caused it. */
    val stopped = CompletableFuture<Unit>()

    /** In the order of their keys. */
    val ranges: List<KeyRange> get() = all.map(Replica::range)

    /** In the order of their keys. */
    val all: List<Replica> get() = table.replicas

    /** A snapshot for upkeep. It includes ranges added by splits. */
    fun activeReplicas(): List<Replica> = if (isStopping) emptyList() else all

    init {
        table.replicas.forEach(::watch)
    }

    /**
     * Every node that keeps any range here, with its address if one of the ranges knows it. Learners count, and
     * so does everyone who is only in the committed or only in the effective members of a range.
     *
     * Any thread may call this, also for each message. It returns a map that never changes, and reads
     * the members of all ranges again only after those of one have changed.
     */
    fun members(): Map<String, InetSocketAddress?> = members.current().members.addresses

    /** The same members, and whether they cover every range. A node that joined later lacks those of the ranges that have not added it yet. */
    fun joinedMembers(): JoinedMembers = members.current()

    /** The nodes among the [members] that vote in any range. It reads the same and is as safe and cheap. */
    fun voters(): Set<String> = members.current().members.voting

    operator fun get(rangeId: Long): Replica = checkNotNull(table.find(rangeId)) { "node $nodeId has no range ${KeyRange.labelOf(rangeId)}" }

    /** Completes when every replica has recovered from what is on the disk. */
    fun start(): CompletableFuture<Unit> = allOf(table.replicas.map(Replica::start))

    /** Stops taking part in the cluster. The caller still owns the database and closes it afterwards. */
    fun stop(): CompletableFuture<Unit> {
        val current = synchronized(lock) {
            isStopping = true
            table.replicas
        }

        // One of them can still have applied a split before it stopped.
        return allOf(current.map(Replica::stop)).thenCompose { if (table.replicas.size > current.size) stop() else CompletableFuture.completedFuture(Unit) }
    }

    /**
     * Calls [onHandled] once the replica of the range has handled [message], or at once if there is
     * none. That is normal right after a split, until this node has applied it as well.
     */
    fun receive(sender: String, rangeId: Long, message: ReplicaMessage, onHandled: () -> Unit) {
        val replica = table.find(rangeId)
        if (replica == null) {
            logger.debug("node {} dropped a message from {} for range {}, which it does not have", nodeId, sender, KeyRange.labelOf(rangeId))
            return onHandled()
        }

        replica.receive(sender, message)
        replica.afterEarlierTasks(onHandled)
    }

    fun connectionLost(stream: PeerStream) {
        for (replica in activeReplicas()) replica.connectionLost(stream)
    }

    /** Runs while the replica that was cut applies the split, so it must not wait for the new ones. */
    private fun add(ranges: List<KeyRange>) {
        val added = ranges.map { opener.open(it, ::add) }
        added.forEach { it.onMembersChanged = members::onChange }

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
        members.onChange()
        added.forEach(::stopAllAfter)
        if (isTooLate) added.forEach(Replica::stop)
    }

    private fun watch(replica: Replica) {
        replica.onMembersChanged = members::onChange
        stopAllAfter(replica)
    }

    private fun stopAllAfter(replica: Replica) {
        replica.stopped.thenRun { stop().whenComplete { _, _ -> stopped.complete(Unit) } }
    }

    companion object {
        /** Opens every range that [database] holds. Fails if it belongs to another identity. A new database gets the ranges of [identity]. */
        fun open(identity: NodeIdentity, database: NodeDatabase, opener: ReplicaOpener): NodeReplicas {
            identity.claim(database)

            return NodeReplicas(identity, RangeList.read(database).map { it.range }, opener)
        }

        private fun allOf(futures: List<CompletableFuture<Unit>>): CompletableFuture<Unit> =
            CompletableFuture.allOf(*futures.toTypedArray()).thenApply { }
    }
}

/** Finds a replica by a key or by the ID of its range. It never changes, so that any thread can use it. */
private class ReplicaTable(val replicas: List<Replica>) {

    private val byStart = replicas.associateByTo(TreeMap()) { it.range.start }
    private val byId = replicas.associateBy { it.range.id }

    fun find(rangeId: Long): Replica? = byId[rangeId]

    /** The replica can have lost the key to a split since this table was made. */
    fun holderOf(key: Bytes): Replica = byStart.floorEntry(key).value

    operator fun plus(added: List<Replica>) = ReplicaTable((replicas + added).sortedBy { it.range.start })
}
