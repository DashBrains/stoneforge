package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.KeyRange
import java.util.TreeMap

/** What one replica knows, with the revision of each part. */
internal data class RangeHolding(
    val range: KeyRange,
    val appliedIndex: Long,
    /** Who kept the range before the first entry of its log. This never changes. */
    val firstMembers: GroupMembers,
    val members: GroupMembers,
    val membersIndex: Long,
    val leader: String?,
    val term: Int,
) {
    fun changedSince(previous: RangeHolding?): Boolean =
        previous == null || range != previous.range || members != previous.members ||
            membersIndex != previous.membersIndex || leader != previous.leader || term != previous.term

    fun merge(report: RangeHolding): RangeHolding {
        val newestBounds = when {
            report.appliedIndex > appliedIndex -> report
            report.appliedIndex < appliedIndex -> this
            // The range's end can become visible just before the split's applied index does.
            report.range.end?.let { KeyRange.isBefore(it, range.end) } == true -> report
            else -> this
        }
        val newestMembers = if (report.membersIndex > membersIndex) report else this
        val newestLeader = if (report.term > term || report.term == term && leader == null) report else this

        return RangeHolding(
            newestBounds.range, newestBounds.appliedIndex, firstMembers, newestMembers.members, newestMembers.membersIndex,
            newestLeader.leader, newestLeader.term,
        )
    }
}

/**
 * What this node has heard of every range of the cluster, its own ones included. Writes run on the routing executor.
 * Readers use one immutable snapshot, without taking a lock.
 *
 * [KeyRange.CLUSTER] is here as well, but [rangeOf] never returns it, because it holds no key of the store.
 */
internal class RangeLocations {

    private val facts = mutableMapOf<Long, RangeHolding>()
    private val holdings = mutableMapOf<String, Set<Long>>()

    @Volatile
    private var view = View(emptyMap(), TreeMap(), emptyMap())

    /** The internal range and then the others in the order of their keys. The same list as before if nothing has changed. */
    val all: List<RangeHolding> get() = view.all

    operator fun get(rangeId: Long): RangeHolding? = view.byId[rangeId]

    fun rangeOf(key: Bytes): RangeHolding? {
        // A range only shrinks at its end. Old bounds can be too wide, never too narrow.
        // A later start takes precedence even when the old bounds still overlap it.
        val candidate = view.byStart.floorEntry(key)?.value

        return candidate?.takeIf { key in it.range }
    }

    fun holdersOf(rangeId: Long): Set<String> = view.holders[rangeId].orEmpty()

    /**
     * Returns how many ranges each node leads. A range whose leader is unknown counts for each of its voters, because
     * any of them could lead it. The internal range does not count.
     */
    fun leaderCounts(): Map<String, Int> =
        view.byStart.values.flatMap { range -> range.leader?.let(::listOf) ?: range.members.voting }.groupingBy { it }.eachCount()

    fun update(sender: String, reports: List<RangeHolding>, removed: Set<Long>, full: Boolean) {
        val last = holdings[sender].orEmpty()
        val present = (if (full) emptySet() else last - removed) + reports.map { it.range.id }
        var changed = present != last
        holdings[sender] = present

        for (report in reports) {
            val before = facts[report.range.id]
            val after = before?.merge(report) ?: report
            if (before != after) {
                facts[report.range.id] = after
                changed = true
            }
        }
        if (!changed) return

        val byStart = facts.values.filterNot { it.range.isCluster }.associateByTo(TreeMap()) { it.range.start }
        val holders = mutableMapOf<Long, MutableSet<String>>()
        for ((node, ranges) in holdings) {
            for (id in ranges) holders.getOrPut(id, ::mutableSetOf).add(node)
        }
        // Retain the latest bounds through outages, even if nobody currently reports holding the range.
        view = View(facts.toMap(), byStart, holders)
    }

    private class View(
        val byId: Map<Long, RangeHolding>,
        val byStart: TreeMap<Bytes, RangeHolding>,
        val holders: Map<Long, Set<String>>,
    ) {
        val all = listOfNotNull(byId[KeyRange.CLUSTER.id]) + byStart.values
    }
}
