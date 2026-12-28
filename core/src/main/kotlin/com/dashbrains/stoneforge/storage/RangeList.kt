package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.raft.proto.RangeRecord
import com.google.protobuf.ByteString
import org.rocksdb.ReadOptions
import org.rocksdb.Snapshot
import org.rocksdb.WriteBatch
import java.nio.ByteBuffer

private val PREFIX = "range/".encodeToByteArray()

/** A range on this node. While it [isHalfReplaced], nobody may use its data. A node that joined later has none at first. */
internal data class LocalRange(val range: KeyRange, val isHalfReplaced: Boolean)

/**
 * The ranges of a node, one record for each. Together they hold every key. Every change is a single
 * batch, so each snapshot of the database shows a complete list. [KeyRange.CLUSTER] has a record as well,
 * but [read] leaves it out, because it holds no key of the store.
 */
internal object RangeList {

    fun put(batch: WriteBatch, database: NodeDatabase, range: KeyRange, isHalfReplaced: Boolean = false) {
        val record = RangeRecord.newBuilder()
            .setStart(ByteString.copyFrom(range.start.toByteArray()))
            .setHalfReplaced(isHalfReplaced)
        range.end?.let { record.setEnd(ByteString.copyFrom(it.toByteArray())) }

        batch.put(database.metadata, keyOf(range.id), record.build().toByteArray())
    }

    fun isHalfReplaced(database: NodeDatabase, range: KeyRange): Boolean =
        database.rocks.get(database.metadata, keyOf(range.id))?.let { RangeRecord.parseFrom(it).halfReplaced } ?: false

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
        return ranges.sortedBy { it.range.start }.also { requireComplete(it.map(LocalRange::range)) }
    }

    private fun keyOf(id: Long): ByteArray = ByteBuffer.allocate(PREFIX.size + Long.SIZE_BYTES).put(PREFIX).putLong(id).array()

    private fun decode(key: ByteArray, value: ByteArray): LocalRange {
        val id = ByteBuffer.wrap(key, PREFIX.size, Long.SIZE_BYTES).getLong()
        val record = RangeRecord.parseFrom(value)
        val end = if (record.hasEnd()) Bytes.of(record.end.toByteArray()) else null

        return LocalRange(KeyRange(id, Bytes.of(record.start.toByteArray()), end), record.halfReplaced)
    }

    /** A gap would leave a key without a range, and two ranges with the same key would both change it. */
    private fun requireComplete(ranges: List<KeyRange>) {
        val followEachOther = ranges.zipWithNext().all { (range, next) -> range.end == next.start }

        check(followEachOther && ranges.firstOrNull()?.start == Bytes.EMPTY && ranges.last().end == null) {
            "the list of ranges is damaged: the ranges do not follow each other"
        }
    }
}

internal fun ByteArray.startsWith(prefix: ByteArray): Boolean = size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }
