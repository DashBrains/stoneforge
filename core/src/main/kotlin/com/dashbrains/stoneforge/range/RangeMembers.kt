package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.raft.Replica
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.NodeIdentity
import java.util.concurrent.atomic.AtomicLong

/**
 * Joins the members of all [replicas] of a node. A node can have a thousand ranges and asks for this with every
 * message, so it keeps the result until [onChange]. Any thread may use it.
 *
 * A node that joined later starts every range with the members that created the cluster. They can be long gone,
 * so a range counts only once its members include this node.
 */
internal class RangeMembers(private val identity: NodeIdentity, private val replicas: () -> List<Replica>) {

    private val changeCount = AtomicLong()

    @Volatile
    private var newest: Joined? = null

    /** Call this after the members of a replica or the list of replicas have changed. */
    fun onChange() {
        changeCount.incrementAndGet()
    }

    /** The committed and the effective members of all ranges together. */
    fun current(): JoinedMembers {
        // Read before the members, so that a change meanwhile makes the next call join them again.
        val count = changeCount.get()
        newest?.let { if (it.changeCount == count) return it.joined }

        val ranges = replicas().map { listOf(it.committedMembers, it.effectiveMembers) }
        val current = ranges.filter { lists -> identity.isFounder || lists.any { identity.nodeId in it.all } }

        return JoinedMembers(GroupMembers.unionOf(current.flatten()), areComplete = current.size == ranges.size).also { newest = Joined(count, it) }
    }

    private class Joined(val changeCount: Long, val joined: JoinedMembers)
}

/** The [members] are not complete while a range has not added this node yet. */
internal class JoinedMembers(val members: GroupMembers, val areComplete: Boolean) {
    companion object {
        val NONE = JoinedMembers(GroupMembers(emptyMap(), emptySet()), areComplete = false)
    }
}
