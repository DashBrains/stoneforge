package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.RangeList
import org.rocksdb.WriteBatch

/**
 * Finds the ranges that this node has become a member of, and in which it has no replica yet. The leader of such a
 * range already sends its messages here, and repeats them until there is somebody to receive them.
 *
 * What the reports say can be out of date. A replica that turns out not to be a member never gets any data and never
 * serves. The bounds of a range can be too wide, but the first data that arrives brings the right ones.
 */
internal class MissingReplicas(private val nodeId: String, private val locations: RangeLocations) {

    private var checked: List<RangeHolding>? = null

    /**
     * Returns the missing ranges. [held] looks at the replicas of this node anew each time, because a split
     * can add one while this runs.
     */
    fun find(held: () -> List<KeyRange>): List<RangeHolding> {
        val all = locations.all
        if (all === checked) return emptyList()

        val candidates = all.filter(::isNewMember)
        val before = held()
        val free = mutableListOf<RangeHolding>()
        // Two missing ranges can overlap as well, if the split between them is known only from the second one.
        for (new in candidates.filter { new -> before.none { it.id == new.range.id } }) {
            if ((before + free.map(RangeHolding::range)).none { it.overlaps(new.range) }) free += new
        }
        // Look again. A range that lost these keys to a split shows its new end only after the new replica is there.
        val present = held().mapTo(mutableSetOf(), KeyRange::id)
        val missing = free.filter { it.range.id !in present }

        // An overlap ends when a local range applies its split, which no report has to announce.
        if (candidates.all { it.range.id in present }) checked = all

        return missing
    }

    /**
     * A node that could vote from the first entry on holds the range already or gets it by a split. It must
     * not start again with nothing, because the others may count on what it had confirmed.
     */
    private fun isNewMember(range: RangeHolding): Boolean = nodeId in range.members.all && nodeId !in range.firstMembers.voting

    private fun KeyRange.overlaps(other: KeyRange): Boolean =
        !isCluster && !other.isCluster && KeyRange.isBefore(start, other.end) && KeyRange.isBefore(other.start, end)

    companion object {
        /** Notes durably that this node has a replica of each of [ranges] but no data of it. A crash from now on changes nothing. */
        fun store(database: NodeDatabase, ranges: List<RangeHolding>) {
            WriteBatch().use { batch ->
                for (range in ranges) {
                    RangeList.put(batch, database, range.range, isHalfReplaced = true)
                    GroupMembers.putFirst(batch, database, range.range, range.firstMembers)
                }
                database.write(batch)
            }
            database.sync()
        }
    }
}
