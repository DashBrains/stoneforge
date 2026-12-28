package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.raft.putFirstRaftState
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.LocalRange
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.RangeList
import org.rocksdb.WriteBatch

/** A replica that this node has to create, because the members of [holding] contain the one with this [number]. */
internal class NewReplica(private val holding: RangeHolding, val number: Long) {
    val range: KeyRange get() = holding.range
    val firstMembers: GroupMembers get() = holding.firstMembers
}

/**
 * Finds the ranges that this node is a member of, and in which it has no replica yet. The leader of such a
 * range already sends its messages here, and repeats them until there is somebody to receive them.
 *
 * Usually the node has just become a member. It can also be one from the start of the range, if it missed the
 * split and has deleted its replica of the range that was cut. The new replica must not vote for itself before it has
 * data, and it never confirmed anything that the others could count on.
 *
 * What the reports say can be out of date. A replica that turns out not to be a member never gets any data and never
 * serves. The bounds of a range can be too wide, but the first data that arrives brings the right ones.
 */
internal class MissingReplicas(
    private val nodeId: String,
    private val locations: RangeLocations,
    /** Returns the highest number of a replica of the range with this ID that this node has deleted. */
    private val highestRemoved: (Long) -> Long?,
) {

    private var checked: List<RangeHolding>? = null

    /**
     * Returns the missing replicas. [held] looks at the replicas of this node anew each time. It contains those that are being
     * deleted, whose keys are still there.
     */
    fun find(held: () -> List<LocalRange>): List<NewReplica> {
        val all = locations.all
        if (all === checked) return emptyList()

        val present = consistent(held)
        val candidates = all.mapNotNull(::newReplicaOf).filterNot { it.isIn(present) || it.wasRemoved() }
        // An overlap ends when a local range applies its split or is deleted, which no report has to announce.
        if (candidates.isEmpty()) checked = all

        val missing = mutableListOf<NewReplica>()
        // Two missing ranges can overlap as well, if the split between them is known only from the second one.
        for (new in candidates) {
            if ((present.map(LocalRange::range) + missing.map(NewReplica::range)).none { it.id == new.range.id || it.overlaps(new.range) }) missing += new
        }

        return missing
    }

    /**
     * A split can run meanwhile. It adds the new range before the old one gives up the keys, so whoever looks only once can see
     * the new end without the new range, and take its keys for free. The next look then shows the new range. Two looks that
     * agree therefore show every key that this node holds. A later split only cuts what they show.
     */
    private fun consistent(held: () -> List<LocalRange>): List<LocalRange> {
        var last = held()
        while (true) {
            val next = held()
            if (next == last) return next

            last = next
        }
    }

    /**
     * Returns this node's member of the range. A range whose only first voter is this node is never missing here, because its
     * replica would lead at once, without the data.
     */
    private fun newReplicaOf(holding: RangeHolding): NewReplica? {
        val own = holding.members.replicaOf(nodeId) ?: return null
        val first = holding.firstMembers.voting

        return if (first.size == 1 && own in first) null else NewReplica(holding, own.number)
    }

    private fun NewReplica.isIn(held: List<LocalRange>) = held.any { it.range.id == range.id && it.number >= number }

    private fun NewReplica.wasRemoved(): Boolean = highestRemoved(range.id).let { it != null && it >= number }

    private fun KeyRange.overlaps(other: KeyRange): Boolean =
        !isCluster && !other.isCluster && KeyRange.isBefore(start, other.end) && KeyRange.isBefore(other.start, end)

    companion object {
        /** Notes durably that this node has these [replicas] but no data of them. A crash from now on changes nothing. */
        fun store(database: NodeDatabase, replicas: List<NewReplica>) {
            WriteBatch().use { batch ->
                for (new in replicas) {
                    RangeList.put(batch, database, LocalRange(new.range, new.number, awaitsData = true))
                    // Those that keep the range from its start have to agree about the first entry of the log. Others get it from the leader.
                    if (new.number == 0L) {
                        putFirstRaftState(batch, database, new.range, new.firstMembers)
                    } else {
                        GroupMembers.putFirst(batch, database, new.range, new.firstMembers)
                    }
                }
                database.write(batch)
            }
            database.sync()
        }
    }
}
