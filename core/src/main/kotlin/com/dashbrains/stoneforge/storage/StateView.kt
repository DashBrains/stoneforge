package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.entrySize
import org.rocksdb.ReadOptions
import org.rocksdb.Snapshot

/** The data of consecutive [ranges] as it was at one moment. Later changes do not show. */
internal class StateView private constructor(
    private val database: NodeDatabase,
    private val snapshot: Snapshot,
    private val ranges: List<KeyRange>,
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
            val appliedIndex = AppliedState.readAppliedIndex(database, range, options)

            database.rocks.newIterator(database.dataOf(range), options).use { iterator ->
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

            return StatePart(range.id, appliedIndex, entries, nextRangeStart, firstMembers, viewEnd = range.end.takeIf { nextRangeStart == null })
        }
    }

    override fun close() = database.releaseSnapshot(snapshot)

    companion object {
        /**
         * Pins the data of [range] and of the ranges after it, up to [end]. Returns `null` if this node
         * cannot tell the state of all these keys, because it replaces the data of one of the ranges or awaits it, does not
         * hold one of them, or has not applied the split at [end].
         *
         * With another [scope] than all, the view can end before [end], but it always holds [range].
         */
        fun open(database: NodeDatabase, range: KeyRange, end: Bytes?, scope: DataScope = DataScope.ALL): StateView? {
            val snapshot = database.openSnapshot()
            val ranges = mutableListOf<KeyRange>()

            try {
                val stored = if (range.isCluster) listOfNotNull(RangeList.find(database, range.id)) else RangeList.read(database, snapshot)
                var expectedStart = range.start
                for (local in stored) {
                    val next = local.range
                    if (next.start < range.start) continue
                    if (!local.isUsable || next.start != expectedStart || ranges.isEmpty() && next.id != range.id) break
                    if (end != null && (next.end == null || next.end > end)) break

                    ranges += next
                    if (next.end == end || scope == DataScope.ONLY_RANGE) return StateView(database, snapshot, ranges)
                    expectedStart = next.end ?: break
                }
                if (scope == DataScope.WHAT_IS_HELD && ranges.isNotEmpty()) return StateView(database, snapshot, ranges)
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
    /** In the last part, where the last range of the view ends. It is `null` if that range has no end. */
    val viewEnd: Bytes? = null,
)
