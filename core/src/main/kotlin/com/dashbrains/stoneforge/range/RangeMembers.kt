package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.raft.Replica
import com.dashbrains.stoneforge.storage.GroupMembers
import java.util.concurrent.atomic.AtomicLong

/**
 * Joins the members of all [replicas] of a node. A node can have a thousand ranges and asks for this with every
 * message, so it keeps the result until [onChange]. Any thread may use it.
 */
internal class RangeMembers(private val replicas: () -> List<Replica>) {

    private val changeCount = AtomicLong()

    @Volatile
    private var newest: Joined? = null

    /** Call this after the members of a replica or the list of replicas have changed. */
    fun onChange() {
        changeCount.incrementAndGet()
    }

    /** The committed and the effective members of all ranges together. */
    fun current(): GroupMembers {
        // Read before the members, so that a change meanwhile makes the next call join them again.
        val count = changeCount.get()
        newest?.let { if (it.changeCount == count) return it.members }

        val members = GroupMembers.unionOf(replicas().flatMap { listOf(it.committedMembers, it.effectiveMembers) })
        newest = Joined(count, members)

        return members
    }

    private class Joined(val changeCount: Long, val members: GroupMembers)
}
