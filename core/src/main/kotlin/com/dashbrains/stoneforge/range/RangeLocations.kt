package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.KeyRange
import java.util.TreeMap

/** What one replica knows, with the revision of each part. */
internal data class RangeHolding(
    val range: KeyRange,
    /** Who kept the range before the first entry of its log. This never changes. */
    val firstMembers: GroupMembers,
    val members: GroupMembers,
    val membersIndex: Long,
    val leader: String?,
    val term: Int,
    /** About how many bytes the range takes on the node that reports, or `null` if that node has not measured it yet. */
    val sizeBytes: Long? = null,
) {
    fun changedSince(previous: RangeHolding?): Boolean =
        previous == null || range != previous.range || members != previous.members ||
            membersIndex != previous.membersIndex || leader != previous.leader || term != previous.term || sizeBytes != previous.sizeBytes

    /** The result has no size, because each node has its own. */
    fun merge(report: RangeHolding): RangeHolding {
        // A split moves the end of a range forward and nothing moves it back, so the narrower one is newer.
        val newestRange = if (report.range.end?.let { KeyRange.isBefore(it, range.end) } == true) report.range else range
        val newestMembers = if (report.membersIndex > membersIndex) report else this
        val newestLeader = if (report.term > term || report.term == term && leader == null) report else this

        return RangeHolding(
            newestRange, firstMembers, newestMembers.members, newestMembers.membersIndex, newestLeader.leader, newestLeader.term,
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

    /** What each node has reported last of its own copies, by the IDs of the ranges. */
    private val holdings = mutableMapOf<String, Map<Long, Copy>>()

    @Volatile
    private var view = View(emptyMap(), TreeMap(), emptyMap(), emptySet())

    /** The internal range and then the others in the order of their keys. The same list as before if nothing has changed. */
    val all: List<RangeHolding> get() = view.all

    operator fun get(rangeId: Long): RangeHolding? = view.byId[rangeId]

    fun rangeOf(key: Bytes): RangeHolding? {
        // A range only shrinks at its end. Old bounds can be too wide, never too narrow.
        // A later start takes precedence even when the old bounds still overlap it.
        val candidate = view.byStart.floorEntry(key)?.value

        return candidate?.takeIf { key in it.range }
    }

    fun holdersOf(rangeId: Long): Set<String> = view.holders[rangeId]?.keys.orEmpty()

    /**
     * Returns the nodes that have applied every split that made [range] end where it does. A split only moves the end
     * forward, so an old report never names a node too early.
     */
    fun holdersUpToEndOf(range: KeyRange): Set<String> = view.holders[range.id].orEmpty().filterValues { it.end == range.end }.keys

    /** Returns the largest size that a member of the range has reported. The copies differ, because each node compacts its files alone. */
    fun sizeOf(rangeId: Long): Long? {
        val members = view.byId[rangeId]?.members?.nodeIds ?: return null

        return view.holders[rangeId].orEmpty().filterKeys { it in members }.values.mapNotNull(Copy::sizeBytes).maxOrNull()
    }

    /** Whether the node has said which ranges it holds, even if it holds none. */
    fun hasReportOf(nodeId: String): Boolean = nodeId in view.reporters

    /**
     * Returns how many ranges each node leads. A range whose leader is unknown counts for each of its voters, because
     * any of them could lead it. The internal range does not count.
     */
    fun leaderCounts(): Map<String, Int> =
        view.byStart.values.flatMap { range -> range.leader?.let(::listOf) ?: range.members.votingNodeIds }.groupingBy { it }.eachCount()

    fun update(sender: String, reports: List<RangeHolding>, removed: Set<Long>, full: Boolean) {
        val last = holdings[sender].orEmpty()
        val present = (if (full) emptyMap() else last - removed) + reports.associate { it.range.id to Copy(it.range.end, it.sizeBytes) }
        var changed = present != last || sender !in holdings
        holdings[sender] = present

        for (report in reports) {
            val before = facts[report.range.id]
            val after = before?.merge(report) ?: report.copy(sizeBytes = null)
            if (before != after) {
                facts[report.range.id] = after
                changed = true
            }
        }
        if (!changed) return

        val byStart = facts.values.filterNot { it.range.isCluster }.associateByTo(TreeMap()) { it.range.start }
        val holders = mutableMapOf<Long, MutableMap<String, Copy>>()
        for ((node, ranges) in holdings) {
            for ((id, copy) in ranges) holders.getOrPut(id, ::mutableMapOf)[node] = copy
        }
        // Retain the latest bounds through outages, even if nobody currently reports holding the range.
        view = View(facts.toMap(), byStart, holders, holdings.keys.toSet())
    }

    private data class Copy(val end: Bytes?, val sizeBytes: Long?)

    private class View(
        val byId: Map<Long, RangeHolding>,
        val byStart: TreeMap<Bytes, RangeHolding>,
        val holders: Map<Long, Map<String, Copy>>,
        val reporters: Set<String>,
    ) {
        val all = listOfNotNull(byId[KeyRange.CLUSTER.id]) + byStart.values
    }
}
