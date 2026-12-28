package com.dashbrains.stoneforge.planning

import com.dashbrains.stoneforge.raft.MembersPlan
import com.dashbrains.stoneforge.raft.MembersStep
import com.dashbrains.stoneforge.raft.Move
import com.dashbrains.stoneforge.raft.Removal
import com.dashbrains.stoneforge.raft.Replacement
import com.dashbrains.stoneforge.storage.NodeState
import java.time.Duration
import java.util.concurrent.CompletableFuture

/** How long a change waits for a node or a majority that does not answer. A restart takes less. */
private val PATIENCE = Duration.ofMinutes(1)

/** A copy gets this long, and one second more for each of its MiB. One that is slower keeps the others waiting for too long. */
private val SHORTEST_COPY_TIME = Duration.ofMinutes(10)
private const val SLOWEST_BYTES_PER_SECOND = 1024 * 1024L

/** The reports usually show the end of a change within a second. */
private val REPORT_LIMIT = Duration.ofSeconds(10)

/** A change that this node has started. The times are those of a clock that never steps back, in nanoseconds. */
internal class RunningChange(val plan: MembersPlan, val result: CompletableFuture<MembersStep.Done>, startedAt: Long) {
    private var members: Set<String>? = null
    private var voters: Set<String>? = null
    private var lastProgress = startedAt
    private var stalledSince: Long? = null
    private var doneSince: Long? = null

    /**
     * Whether the change is done and [range] shows that. Until then, the plan still counts. The next decision would otherwise be made
     * for the members from before.
     */
    fun isOver(range: RangeView, now: Long): Boolean {
        val since = doneSince ?: now.also { doneSince = it }
        val isReported = range.members == range.membersAfter(plan) && (plan.newNode == null || plan.newNode in range.voters)

        return isReported || now - since >= REPORT_LIMIT.toNanos()
    }

    /** Returns why the change should end early, or `null` if it can go on. Call this about once a second. */
    fun reasonToGiveUp(view: ClusterView, range: RangeView, now: Long): GivingUp? {
        if (range.members != members || range.voters != voters) {
            members = range.members
            voters = range.voters
            lastProgress = now
        }
        val isStalled = !view.hasMajority(range) || plan.neededNodes.any { !view.isUp(it) }
        val since = if (isStalled) stalledSince ?: now else null
        stalledSince = since

        val obstacle = view.obstacleTo(plan, range)
        val copyTime = SHORTEST_COPY_TIME.plusSeconds((range.sizeBytes ?: 0) / SLOWEST_BYTES_PER_SECOND)
        return when {
            obstacle != null -> GivingUp(obstacle)
            since != null && now - since >= PATIENCE.toNanos() -> GivingUp("not enough nodes answer")
            now - lastProgress >= copyTime.toNanos() -> GivingUp("it takes too long", isTooSlow = true)
            else -> null
        }
    }
}

/** A change that was too slow lets other ranges go first. */
internal class GivingUp(val reason: String, val isTooSlow: Boolean = false)

/** Returns why [plan] no longer fits the cluster, or `null` if it does. The next decision then finds a better one for the [range]. */
internal fun ClusterView.obstacleTo(plan: MembersPlan, range: RangeView): String? {
    val newNode = plan.newNode
    val lost = plan.neededNodes.firstOrNull { healthOf(it) == NodeHealth.LOST }
    val lostVoter = range.voters.firstOrNull { healthOf(it) == NodeHealth.LOST }
    val removed = when (plan) {
        is Move -> plan.from
        is Replacement -> plan.old
        is Removal -> plan.node
    }

    return when {
        newNode != null && nodes[newNode]?.state != NodeState.ACTIVE -> "$newNode gets no more data"
        lost != null -> "$lost is lost"
        plan is Replacement && removed != null && removed in range.voters && isUp(removed) -> "$removed is back"
        // The lost one has to go instead, or the range would have a usable copy less.
        lostVoter != null && lostVoter != removed && plan !is Replacement && range.voters.size > voterCount -> "$lostVoter is lost and has to leave first"
        else -> null
    }
}

/** The nodes that have to answer until the plan is done. */
private val MembersPlan.neededNodes: List<String>
    get() = when (this) {
        is Move -> listOf(from, to)
        is Replacement -> listOf(new)
        is Removal -> if (isLost) emptyList() else listOf(node)
    }

/** For the log. */
internal fun MembersPlan.describe(rangeId: String): String = when (this) {
    is Move -> "moving range $rangeId from $from to $to"
    is Replacement -> if (old == null) "adding $new to range $rangeId" else "replacing $old by $new in range $rangeId"
    is Removal -> "removing $node from range $rangeId"
}
