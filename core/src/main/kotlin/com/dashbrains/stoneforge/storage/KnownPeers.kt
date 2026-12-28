package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.raft.proto.KnownPeerRecord
import org.rocksdb.WriteBatch
import java.util.concurrent.ConcurrentHashMap

// The slash after byte eight distinguishes these keys from names following a range ID.
private val PEER_PREFIX = "peers/v4/".encodeToByteArray()

/**
 * The first instance that a node met of each founder that is not registered in the list of nodes yet. Until then,
 * nothing else shows that a founder has lost its data. A node that joins gets the entries of the member it asks.
 * An entry stays after the registration, but no longer counts.
 */
internal class KnownPeers(private val database: NodeDatabase) : AutoCloseable {
    private val instances = ConcurrentHashMap<String, Long>()
    private var isClosed = false

    init {
        database.rocks.newIterator(database.metadata).use { iterator ->
            iterator.seek(PEER_PREFIX)
            while (iterator.isValid && iterator.key().startsWith(PEER_PREFIX)) {
                val id = iterator.key().decodeToString(startIndex = PEER_PREFIX.size)
                val instanceId = KnownPeerRecord.parseFrom(iterator.value()).instanceId
                check(instanceId != 0L) { "the known peer record for $id has no instance ID" }
                instances[id] = instanceId
                iterator.next()
            }
            iterator.status()
        }
    }

    operator fun get(id: String): Long? = instances[id]

    /** Only call for a founder. If two instances arrive together, both calls see the one that won. */
    fun remember(id: String, instanceId: Long): Long = instances[id] ?: synchronized(this) {
        check(!isClosed) { "the known peers table is closed" }

        instances.getOrPut(id) {
            WriteBatch().use { batch ->
                put(batch, database, id, instanceId)
                database.write(batch)
            }
            database.sync()

            instanceId
        }
    }

    /** Blocks until all writes are finished and prevents later writes before the database closes. */
    @Synchronized
    override fun close() {
        isClosed = true
    }

    companion object {
        fun put(batch: WriteBatch, database: NodeDatabase, id: String, instanceId: Long) =
            batch.put(database.metadata, PEER_PREFIX + id.encodeToByteArray(), KnownPeerRecord.newBuilder().setInstanceId(instanceId).build().toByteArray())
    }
}
