package com.dashbrains.stoneforge.planning

/**
 * Returns two nodes whose loads could clearly be more even, or `null` if there are none. The loads of two nodes may differ by the
 * lightest range that only the fuller one has, plus the margin. Then no range could move and leave the two clearly closer together.
 * All ranges have to be complete, so that each range which the target lacks can move.
 */
internal fun unevenNodes(view: ClusterView): String? {
    val loads = view.loads(emptyMap())
    val usable = view.nodes.keys.filter(view::isTarget)

    for (from in usable) for (to in usable) {
        val difference = loads.getValue(from) - loads.getValue(to)
        if (difference <= 0) continue

        // The ranges of the fuller node cannot all be on the other one as well.
        val lightest = view.ranges.filter { from in it.voters && to !in it.voters }.minOf { it.weight }
        if (difference > lightest + toleratedDifference(loads.getValue(from))) return "$from has $difference bytes more than $to: $loads"
    }

    return null
}
