package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.raft.proto.RemovedReplicaRecord
import org.rocksdb.WriteBatch
import java.nio.ByteBuffer

private val PREFIX = "removed_replica/".encodeToByteArray()

/**
 * Remembers which replicas this node had and deleted. What the other nodes report can be old. Without the note, such a
 * report would make this node create a replica that has forgotten what it once confirmed.
 */
internal object RemovedReplicas {

    /** Returns the highest number of a deleted replica of the range, or `null` if this node never deleted one. */
    fun highestNumber(database: NodeDatabase, rangeId: Long): Long? =
        database.rocks.get(database.metadata, keyOf(rangeId))?.let { RemovedReplicaRecord.parseFrom(it).number }

    /** The [number] has to be higher than that of every earlier replica of the range on this node. */
    fun put(batch: WriteBatch, database: NodeDatabase, rangeId: Long, number: Long) =
        batch.put(database.metadata, keyOf(rangeId), RemovedReplicaRecord.newBuilder().setNumber(number).build().toByteArray())

    private fun keyOf(rangeId: Long): ByteArray = ByteBuffer.allocate(PREFIX.size + Long.SIZE_BYTES).put(PREFIX).putLong(rangeId).array()
}
