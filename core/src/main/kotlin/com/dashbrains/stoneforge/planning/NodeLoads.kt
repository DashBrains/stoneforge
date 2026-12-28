package com.dashbrains.stoneforge.planning

import com.dashbrains.stoneforge.raft.MembersPlan
import kotlin.math.abs

/** Every range costs a log, memory and heartbeats, however little data it has. This lets many empty ranges spread as well. */
internal const val RANGE_OVERHEAD_BYTES = 1024 * 1024L

/** The part of its load that a node may have too much. */
private const val TOLERATED_PART = 20

/** What a copy of the range adds to the load of its node. */
internal val RangeView.weight: Long get() = (sizeBytes ?: 0) + RANGE_OVERHEAD_BYTES

/** Returns the load of each node of the cluster once all [plans] are done. */
internal fun ClusterView.loads(plans: Map<Long, MembersPlan>): Map<String, Long> {
    val loads = nodes.keys.associateWithTo(mutableMapOf()) { 0L }
    for (range in ranges) {
        for (node in range.membersAfter(plans[range.id])) loads.computeIfPresent(node) { _, load -> load + range.weight }
    }

    return loads
}

/**
 * How much more than the weight of a range the loads of two nodes must differ before that range moves. The sizes are estimates, and
 * without this distance a small error could send a range back and forth.
 *
 * Each move between nodes whose loads differ by more than the weight makes the sum of the squared loads smaller. So the moves come
 * to an end.
 */
internal fun toleratedDifference(sourceLoad: Long): Long = RANGE_OVERHEAD_BYTES / 2 + sourceLoad / TOLERATED_PART

/** Picks the range whose move leaves the two nodes closest together, or `null` if no move makes them clearly more even. */
internal fun bestToMove(candidates: List<RangeView>, sourceLoad: Long, targetLoad: Long): RangeView? {
    val difference = sourceLoad - targetLoad

    return candidates.filter { it.weight + toleratedDifference(sourceLoad) < difference }.minByOrNull { abs(difference - 2 * it.weight) }
}
