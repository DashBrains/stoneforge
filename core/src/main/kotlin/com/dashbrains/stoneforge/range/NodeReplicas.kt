package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.KeyValueStore
import com.dashbrains.stoneforge.raft.Replica
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.NodeIdentity
import org.slf4j.LoggerFactory
import java.util.concurrent.CompletableFuture

private val logger = LoggerFactory.getLogger(NodeReplicas::class.java)

/**
 * The replicas of all ranges on one node. They take part in the cluster together. If one stops, for
 * example because its storage failed, the others stop as well.
 */
internal class NodeReplicas private constructor(private val identity: NodeIdentity, private val replicas: Map<KeyRange, Replica>) {

    private val byId = replicas.mapKeys { (range, _) -> range.id }

    /** Sends each call to its range. */
    val store: KeyValueStore = RangedStore(replicas)

    /** Completes when no replica takes part in the cluster anymore, whether [stop] or a failure caused it. */
    val stopped: CompletableFuture<Unit> = allOf(replicas.values.map { it.stopped })

    init {
        for (replica in replicas.values) replica.stopped.thenRun { stop() }
    }

    operator fun get(rangeId: Int): Replica = byId.getValue(rangeId)

    /** Completes when every replica has recovered from what is on the disk. */
    fun start(): CompletableFuture<Unit> = allOf(replicas.values.map(Replica::start))

    /** Stops taking part in the cluster. The caller still owns the database and closes it afterwards. */
    fun stop(): CompletableFuture<Unit> = allOf(replicas.values.map(Replica::stop))

    /** Calls [onHandled] once the replica of the range has handled [message], or at once if there is none. */
    fun receive(sender: String, rangeId: Int, message: ReplicaMessage, onHandled: () -> Unit) {
        val replica = byId[rangeId]
        if (replica == null) {
            logger.warn("node {} dropped a message from {} for range {}, which it does not have", identity.nodeId, sender, rangeId)
            return onHandled()
        }

        replica.receive(sender, message)
        replica.afterEarlierTasks(onHandled)
    }

    companion object {
        /** Opens every range of [identity] with [openReplica]. Fails if [database] belongs to another identity. */
        fun open(identity: NodeIdentity, database: NodeDatabase, openReplica: (KeyRange) -> Replica): NodeReplicas {
            identity.claim(database)

            return NodeReplicas(identity, KeyRange.cutAt(identity.splitKeys).associateWith(openReplica))
        }

        private fun allOf(futures: List<CompletableFuture<Unit>>): CompletableFuture<Unit> =
            CompletableFuture.allOf(*futures.toTypedArray()).thenApply { }
    }
}
