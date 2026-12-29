package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.raft.proto.NodeListRecord
import org.rocksdb.WriteBatch
import org.slf4j.LoggerFactory

private val logger = LoggerFactory.getLogger(StoredNodeList::class.java)

/** No range uses this key, because the names after the ID of a range are different ones. */
private val LIST_KEY = "node_list".encodeToByteArray()

/**
 * The newest list of the nodes that this node has seen. It can come from the node's own copy of
 * [KeyRange.CLUSTER] or from any other node. The list is on the disk before anyone acts on it, so a
 * restart never takes the node back to an earlier one.
 */
internal class StoredNodeList(private val database: NodeDatabase, private val identity: NodeIdentity) : AutoCloseable {

    @Volatile
    var current: NodeList = database.rocks.get(database.metadata, LIST_KEY)?.let { NodeList.of(NodeListRecord.parseFrom(it)) } ?: NodeList.EMPTY
        private set

    /** Runs after [current] has changed, on the thread that brought the new list. */
    @Volatile
    var onChange: () -> Unit = {}

    private var isClosed = false

    /** Why this node does not belong to the cluster, or `null` if the list does not exclude it. The reason never goes away. */
    val exclusion: String?
        get() {
            val own = current[identity.nodeId] ?: return null

            return when {
                own.isRemoved -> "node ${identity.nodeId} was removed from the cluster. $ADVICE"
                own.isUnregistered -> null
                own.instanceId != identity.instanceId ->
                    "node ${identity.nodeId} belongs to the cluster with another data directory, so this one has lost its data. $ADVICE"
                else -> null
            }
        }

    /**
     * Keeps [list] if it is newer than the current one. Every list that a node of this cluster has is the result of
     * committed entries, so it does not matter who sent it. One that contradicts what this node knows comes from
     * another cluster.
     */
    fun offer(list: NodeList) {
        val isNew = synchronized(this) {
            if (isClosed || list.version <= current.version) return

            if (!list.canFollow(current)) {
                logger.error("node {} got a list of nodes that belongs to another cluster, check the member addresses", identity.nodeId)
                return
            }
            store(list)
            val before = current
            current = list
            list.nodes != before.nodes
        }

        if (isNew) logger.info("node {} knows the nodes {} as of version {}", identity.nodeId, list.activeIds, list.version)
        onChange()
    }

    private fun store(list: NodeList) {
        WriteBatch().use { batch ->
            put(batch, database, list)
            database.write(batch)
        }
        database.sync()
    }

    /** Waits until all writes are finished and prevents later ones before the database closes. */
    @Synchronized
    override fun close() {
        isClosed = true
    }

    companion object {
        private const val ADVICE = "Do not start it with this data again. If you still need the machine, start it as a new node with an empty directory and a new ID."

        fun put(batch: WriteBatch, database: NodeDatabase, list: NodeList) = batch.put(database.metadata, LIST_KEY, list.toRecord().toByteArray())
    }
}
