package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.raft.proto.RangeRecord
import com.google.protobuf.ByteString
import org.rocksdb.ReadOptions
import org.rocksdb.Snapshot
import org.rocksdb.WriteBatch
import java.nio.ByteBuffer

private val PREFIX = "range/".encodeToByteArray()

/**
 * A range on this node, of which it has the replica [number]. While the data [isHalfReplaced], nobody may use it. A node
 * that became a member later [awaitsData], and its empty replica does not mean that the keys are absent.
 */
internal data class LocalRange(
    val range: KeyRange,
    val number: Long = 0,
    val isHalfReplaced: Boolean = false,
    val awaitsData: Boolean = false,
) {
    val isUsable: Boolean get() = !isHalfReplaced && !awaitsData
}

/**
 * The ranges of a node, one record for each. There are gaps between them if other nodes hold the rest. Every
 * change is a single batch, so each snapshot of the database shows a complete list. If the node holds
 * [KeyRange.CLUSTER], that has a record as well, but [read] leaves it out, because it holds no key of the store.
 */
internal object RangeList {

    fun put(batch: WriteBatch, database: NodeDatabase, local: LocalRange) {
        val record = RangeRecord.newBuilder()
            .setStart(ByteString.copyFrom(local.range.start.toByteArray()))
            .setHalfReplaced(local.isHalfReplaced)
            .setAwaitsFirstData(local.awaitsData)
            .setReplicaNumber(local.number)
        local.range.end?.let { record.setEnd(ByteString.copyFrom(it.toByteArray())) }

        batch.put(database.metadata, keyOf(local.range.id), record.build().toByteArray())
    }

    fun delete(batch: WriteBatch, database: NodeDatabase, rangeId: Long) = batch.delete(database.metadata, keyOf(rangeId))

    /** Returns what this node holds of the range, or `null` if it has no replica of it. */
    fun find(database: NodeDatabase, rangeId: Long): LocalRange? {
        val key = keyOf(rangeId)

        return database.rocks.get(database.metadata, key)?.let { decode(key, it) }
    }

    /** Returns the ranges in key order, as they were at [snapshot] or as they are now. */
    fun read(database: NodeDatabase, snapshot: Snapshot? = null): List<LocalRange> {
        val ranges = mutableListOf<LocalRange>()

        ReadOptions().use { options ->
            snapshot?.let(options::setSnapshot)

            database.rocks.newIterator(database.metadata, options).use { iterator ->
                iterator.seek(PREFIX)

                while (iterator.isValid && iterator.key().startsWith(PREFIX)) {
                    // The other records of a range start with its ID, which can look like this prefix. All of them are longer.
                    if (iterator.key().size == PREFIX.size + Long.SIZE_BYTES) ranges += decode(iterator.key(), iterator.value())
                    iterator.next()
                }

                iterator.status()
            }
        }

        ranges.removeAll { it.range.isCluster }
        return ranges.sortedBy { it.range.start }.also { requireDisjoint(it.map(LocalRange::range)) }
    }

    private fun keyOf(id: Long): ByteArray = ByteBuffer.allocate(PREFIX.size + Long.SIZE_BYTES).put(PREFIX).putLong(id).array()

    private fun decode(key: ByteArray, value: ByteArray): LocalRange {
        val id = ByteBuffer.wrap(key, PREFIX.size, Long.SIZE_BYTES).getLong()
        val record = RangeRecord.parseFrom(value)
        val end = if (record.hasEnd()) Bytes.of(record.end.toByteArray()) else null

        return LocalRange(
            KeyRange(id, Bytes.of(record.start.toByteArray()), end), record.replicaNumber,
            isHalfReplaced = record.halfReplaced, awaitsData = record.awaitsFirstData,
        )
    }

    /** Two local ranges cannot apply changes to the same key. */
    private fun requireDisjoint(ranges: List<KeyRange>) {
        check(ranges.all { it.end == null || it.start < it.end } &&
            ranges.zipWithNext().all { (range, next) -> range.end?.let { it <= next.start } == true }) {
            "the list of ranges is damaged: the ranges overlap or have invalid bounds"
        }
    }
}

internal fun ByteArray.startsWith(prefix: ByteArray): Boolean = size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }
