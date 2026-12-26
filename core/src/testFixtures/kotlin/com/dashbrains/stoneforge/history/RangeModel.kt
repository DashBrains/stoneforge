package com.dashbrains.stoneforge.history

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.ScanPage
import com.dashbrains.stoneforge.Write

/** What a store does at the ends of its ranges, one of which starts at each of [splitKeys]. It uses none of the store's code. */
class RangeModel(private val splitKeys: List<Bytes>) {

    /** Returns the page that [scan] reads if the store holds [entries], which must be in key order. */
    fun page(entries: List<Entry>, scan: Scan): ScanPage {
        val end = scan.end
        val nextRange = splitKeys.firstOrNull { it > scan.start }?.takeIf { end == null || it < end }
        val pageEnd = nextRange ?: end
        val matching = entries.filter { it.key >= scan.start && (pageEnd == null || it.key < pageEnd) }

        return ScanPage(matching.take(scan.limit), matching.getOrNull(scan.limit)?.key ?: nextRange)
    }

    /** Returns the answer to a [write] with keys in more than one range, or `null` if they lie in one. */
    fun refusal(write: Write): CrossedRanges? {
        val keys = write.mutations.map { it.key } + write.conditions.map { it.key }
        val splitKey = splitKeys.firstOrNull { it > keys.min() } ?: return null

        return if (keys.max() >= splitKey) CrossedRanges(splitKey) else null
    }
}
