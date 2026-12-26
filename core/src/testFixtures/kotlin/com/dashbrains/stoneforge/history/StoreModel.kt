package com.dashbrains.stoneforge.history

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.ScanPage
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import java.util.TreeMap

/**
 * What a store holds at one moment, and what it answers then. A range starts at each of [splitKeys].
 * It uses none of the store's code.
 */
data class StoreModel(val entries: Map<Bytes, Bytes> = emptyMap(), val splitKeys: Set<Bytes> = emptySet()) {

    fun page(scan: Scan): ScanPage {
        val end = scan.end
        val nextRange = splitKeys.filter { it > scan.start && (end == null || it < end) }.minOrNull()
        val pageEnd = nextRange ?: end
        val matching = TreeMap(entries).tailMap(scan.start).filterKeys { pageEnd == null || it < pageEnd }.map { (key, value) -> Entry(key, value) }

        return ScanPage(matching.take(scan.limit), matching.getOrNull(scan.limit)?.key ?: nextRange)
    }

    /**
     * Returns the possible answers to a [write] with keys in more than one range, or nothing if they
     * lie in one. A node names a range that it knows, and it can miss that this one was cut again.
     */
    fun refusals(write: Write): Set<CrossedRanges> {
        val keys = write.mutations.map { it.key } + write.conditions.map { it.key }

        return splitKeys.filter { it > keys.min() && it <= keys.max() }.map(::CrossedRanges).toSet()
    }

    /** Returns the store after [write], whose keys lie in one range, and the answer to it. */
    fun apply(write: Write): Pair<StoreModel, WriteResult> {
        val failed = write.conditions.firstOrNull { entries[it.key] != it.expectedValue }
        if (failed != null) return this to WriteResult.ConditionFailed(failed.key)

        val changed = entries.toMutableMap()
        for (mutation in write.mutations) {
            when (mutation) {
                is Mutation.Put -> changed[mutation.key] = mutation.value
                is Mutation.Delete -> changed.remove(mutation.key)
            }
        }

        return copy(entries = changed) to WriteResult.Applied
    }

    fun split(key: Bytes) = copy(splitKeys = splitKeys + key)
}
