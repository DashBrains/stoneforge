package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.AutoSplit
import com.dashbrains.stoneforge.Bytes
import kotlin.math.abs

/** Each part of a split holds at least this share of the limit. Otherwise every new group next to a very large one would get a range of its own. */
private const val SMALLEST_PART = 0.1

internal sealed interface SplitChoice {
    /** The range holds less than its files suggest, for example because keys were deleted. */
    data object BelowLimit : SplitChoice

    /** The range holds one group, or it is too large but no place between two groups leaves enough on both sides. */
    data object NoPlace : SplitChoice
    data class At(val key: Bytes) : SplitChoice
}

/**
 * Takes the keys of a range in order and finds the start of a group at which to cut it. The first part
 * gets about half of the limit. For a range that has just passed the limit, that is the middle. A
 * range that is much larger loses one such part after the other, and nobody has to read all of it.
 */
internal class SplitSearch(private val settings: AutoSplit) {

    private val target = settings.maxRangeBytes / 2.0
    private val smallestPart = settings.maxRangeBytes * SMALLEST_PART
    private var bytes = 0L
    private var group: Bytes? = null
    private var cut: Cut? = null

    /** Whether the remaining keys cannot change the [choice] anymore. */
    val isDone: Boolean get() = choice is SplitChoice.At

    val choice: SplitChoice
        get() {
            val cut = cut

            return when {
                bytes <= settings.maxRangeBytes -> SplitChoice.BelowLimit
                cut == null || bytes - cut.bytesBefore < smallestPart -> SplitChoice.NoPlace
                else -> SplitChoice.At(cut.key)
            }
        }

    fun add(key: Bytes, size: Long) {
        val start = settings.keyGrouping.startOf(key)
        if (group != null && start != group) considerCut(start)

        group = start
        bytes += size
    }

    private fun considerCut(key: Bytes) {
        val last = cut
        val isCloser = last == null || abs(bytes - target) < abs(last.bytesBefore - target)
        if (bytes >= smallestPart && isCloser) cut = Cut(key, bytes)
    }

    private class Cut(val key: Bytes, val bytesBefore: Long)
}
