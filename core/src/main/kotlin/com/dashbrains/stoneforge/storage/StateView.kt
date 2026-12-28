package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.entrySize
import org.rocksdb.ReadOptions
import org.rocksdb.Snapshot

/** Stands for a range that a node knows but holds no data of. Every range that a split created has a higher index. */
internal const val NO_DATA_INDEX = 0L

/** The user data of consecutive [ranges] as it was at one moment. Later changes do not show. */
internal class StateView private constructor(
    private val database: NodeDatabase,
    private val snapshot: Snapshot,
    private val ranges: List<KeyRange>,
    /** Whether the ranges after the first one show without their data. */
    private val onlyFirstRange: Boolean,
) : AutoCloseable {

    /**
     * Reads from [start] on, which must not lie above the last range. The part stays in one range and
     * ends with the entry that brings it to [maxBytes].
     */
    fun read(start: Bytes, maxBytes: Int): StatePart {
        val range = ranges.last { it === ranges.first() || it.start <= start }
        val entries = mutableListOf<Entry>()
        var size = 0L

        ReadOptions().setSnapshot(snapshot).use { options ->
            val firstMembers = GroupMembers.readFirst(database, range, options)
            val nextRangeStart = range.end.takeIf { range !== ranges.last() }
            if (onlyFirstRange && range !== ranges.first()) return StatePart(range.id, NO_DATA_INDEX, entries, nextRangeStart, firstMembers)

            val appliedIndex = AppliedState.readAppliedIndex(database, range, options)

            database.rocks.newIterator(database.userData, options).use { iterator ->
                iterator.seek(maxOf(start, range.start).toByteArray())

                while (iterator.isValid) {
                    val key = Bytes.of(iterator.key())
                    if (key !in range) break
                    if (size >= maxBytes) return StatePart(range.id, appliedIndex, entries, nextKey = key, firstMembers)

                    val value = Bytes.of(iterator.value())
                    entries += Entry(key, value)
                    size += entrySize(key, value)
                    iterator.next()
                }

                iterator.status()
            }

            return StatePart(range.id, appliedIndex, entries, nextRangeStart, firstMembers)
        }
    }

    override fun close() = database.releaseSnapshot(snapshot)

    companion object {
        /**
         * Pins the data of [range] and of the ranges after it, up to [end]. Returns `null` if this node
         * cannot tell the state of all these keys, because it replaces the data of one of the ranges or
         * has not applied the split at [end].
         */
        fun open(database: NodeDatabase, range: KeyRange, end: Bytes?, onlyFirstRange: Boolean = false): StateView? {
            val snapshot = database.openSnapshot()
            val ranges = mutableListOf<KeyRange>()

            try {
                var expectedStart = range.start
                for ((next, isHalfReplaced) in RangeList.read(database, snapshot)) {
                    if (next.start < range.start) continue
                    if (isHalfReplaced || next.start != expectedStart || ranges.isEmpty() && next.id != range.id) break
                    if (end != null && (next.end == null || next.end > end)) break

                    ranges += next
                    if (next.end == end) return StateView(database, snapshot, ranges, onlyFirstRange)
                    expectedStart = next.end ?: break
                }
            } catch (failure: Throwable) {
                database.releaseSnapshot(snapshot)
                throw failure
            }
            database.releaseSnapshot(snapshot)

            return null
        }
    }
}

/**
 * Consecutive [entries] of the range [rangeId], whose data is that after the entry at [appliedIndex].
 * The next part starts at [nextKey], which is `null` in the last one.
 */
internal data class StatePart(
    val rangeId: Long,
    val appliedIndex: Long,
    val entries: List<Entry>,
    val nextKey: Bytes?,
    /** Who kept the range when a split created it, or `null` for the nodes that created the cluster. */
    val firstMembers: GroupMembers? = null,
)
