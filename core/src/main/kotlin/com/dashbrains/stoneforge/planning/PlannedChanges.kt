package com.dashbrains.stoneforge.planning

import com.dashbrains.stoneforge.raft.MembersPlan
import com.dashbrains.stoneforge.raft.Move
import com.dashbrains.stoneforge.raft.Removal
import com.dashbrains.stoneforge.raft.Replacement

/** Changes copy much data, so only a few of them may take disk and network from the clients at a time. */
internal const val MAX_RUNNING_CHANGES = 4

internal data class PlannedChange(val rangeId: Long, val plan: MembersPlan)

/**
 * Decides which changes to start now, next to those that run already. It starts none if all is well, or if the rest has to wait.
 *
 * Missing copies come first, then lost nodes, then copies that nobody needs, then the nodes that leave, and last an even load. While
 * a missing or lost copy waits for a busy node, nothing moves, because a move could keep that node busy for longer.
 */
internal fun planChanges(view: ClusterView): List<PlannedChange> = if (view.reachesMajority) Planning(view).choose() else emptyList()

private class Planning(private val view: ClusterView) {
    private val plans = view.running.toMutableMap()
    private val chosen = mutableListOf<PlannedChange>()

    /** Whether a range needs a copy that can start as soon as a busy node is free. */
    private var isCopyWaiting = false

    /** The nodes with an unfinished copy that the node that planned before has begun. It counts like a plan, or the disk would get two. */
    private val copying = view.ranges.filter { it.id !in plans && view.hasMajority(it) }.flatMapTo(mutableSetOf()) { it.learners }

    /** Is `null` after each new plan until somebody asks. */
    private var knownLoads: Map<String, Long>? = null
    private val loads: Map<String, Long> get() = knownLoads ?: view.loads(plans).also { knownLoads = it }

    private val isFull: Boolean get() = plans.size >= MAX_RUNNING_CHANGES

    fun choose(): List<PlannedChange> {
        // Those with the fewest copies left come first. The order of the others stays the same.
        val ranges = view.ranges.filter { it.id !in plans && !it.isSetAside && view.hasMajority(it) }.sortedBy { it.voters.count(view::isUp) }

        forEachIdle(ranges, ::addMissingVoter)
        forEachIdle(ranges, ::replaceLostVoter)
        forEachIdle(ranges, ::removeSurplusVoter)
        forEachIdle(ranges, ::removeAbandonedLearner)
        if (!isCopyWaiting) forEachIdle(ranges, ::emptyLeavingNode)
        if (!isCopyWaiting) balance(ranges)

        return chosen
    }

    private fun forEachIdle(ranges: List<RangeView>, planFor: (RangeView) -> MembersPlan?) {
        for (range in ranges) {
            if (isFull) return
            if (range.id !in plans) planFor(range)?.let { start(range, it) }
        }
    }

    private fun start(range: RangeView, plan: MembersPlan) {
        plans[range.id] = plan
        chosen += PlannedChange(range.id, plan)
        knownLoads = null
    }

    private fun addMissingVoter(range: RangeView): MembersPlan? {
        if (range.voters.size >= view.voterCount) return null

        return targetFor(range)?.let { Replacement(old = null, new = it) }
    }

    private fun replaceLostVoter(range: RangeView): MembersPlan? {
        val lost = range.voters.firstOrNull { view.healthOf(it) == NodeHealth.LOST } ?: return null
        if (range.voters.size > view.voterCount) return Removal(lost, isLost = true)

        return targetFor(range)?.let { Replacement(lost, it) }
    }

    /**
     * Waits while a voter is out of reach. If it comes back, the range has a copy to spare again. If it is lost, it is the one to
     * remove. Taking away one that is up would leave fewer usable copies than the range needs.
     */
    private fun removeSurplusVoter(range: RangeView): MembersPlan? {
        if (range.voters.size <= view.voterCount || !range.voters.all(view::isUp)) return null

        val order = compareBy<String>({ view.isLeaving(it) }, { loads[it] }, { it })
        return Removal(range.voters.maxWith(order), isLost = false)
    }

    private fun removeAbandonedLearner(range: RangeView): MembersPlan? {
        val staying = range.voters.count { view.healthOf(it) != NodeHealth.LOST && !view.isLeaving(it) }
        // A learner that is up already has some of the data, so it takes the place that is still open. There is only one place.
        val kept = if (staying < view.voterCount) candidatesFor(range).filter { it in range.learners }.minOrNull() else null
        val learner = range.abandoned.firstOrNull { it != kept } ?: return null

        return Removal(learner, isLost = !view.isUp(learner))
    }

    private fun emptyLeavingNode(range: RangeView): MembersPlan? {
        val leaving = range.voters.filter { view.isLeaving(it) && view.isUp(it) }
        if (leaving.isEmpty() || range.voters.size != view.voterCount) return null

        val target = targetFor(range, isUrgent = false)
        // The leader refuses a move while another node is joining the range.
        if (target == null || range.learners.any { it != target }) return null

        val source = leaving.firstOrNull { !isSource(it) }
        if (source == null) isCopyWaiting = true

        return source?.let { Move(it, target) }
    }

    /**
     * Returns the node with the least data that can get a new copy of the range, or `null` if there is none or all of them are busy.
     * Only a copy that is not [isUrgent] waits for one that the node that planned before has begun.
     */
    private fun targetFor(range: RangeView, isUrgent: Boolean = true): String? {
        val candidates = candidatesFor(range)
        val free = candidates.filterNot { if (isUrgent || it in range.learners) isTargetOfPlan(it) else isReceiving(it) }
        if (free.isEmpty() && candidates.isNotEmpty()) isCopyWaiting = true

        return free.minWithOrNull(compareBy({ loads[it] }, { it }))
    }

    /** A learner that is up comes first, because it has some of the data. A node that was too slow is better than none. */
    private fun candidatesFor(range: RangeView): List<String> {
        val learners = range.learners.filter(view::isTarget)
        val others = view.nodes.keys.filter { view.isTarget(it) && it !in range.members }

        return listOf(learners - range.tooSlow, others - range.tooSlow, learners, others).firstOrNull { it.isNotEmpty() }.orEmpty()
    }

    private fun isReceiving(nodeId: String): Boolean = isTargetOfPlan(nodeId) || nodeId in copying

    private fun isTargetOfPlan(nodeId: String): Boolean = plans.values.any { it.newNode == nodeId }

    /** The dead node of a replacement does not count, because the leaders send the data. */
    private fun isSource(nodeId: String): Boolean = plans.values.any { it is Move && it.from == nodeId }

    /**
     * Does nothing while a node is out of reach. A node that restarts would otherwise set off moves which have to be undone, and
     * ranges that already have a copy less would be copied at the worst moment. A lost node does not count, because it takes no data.
     * It also waits until the size of every range is known. A range that looks empty would attract too much.
     */
    private fun balance(ranges: List<RangeView>) {
        if (view.nodes.values.any { it.health == NodeHealth.DOWN }) return
        if (view.ranges.any { it.sizeBytes == null && view.hasMajority(it) }) return

        val movable = ranges.filter { it.voters.size == view.voterCount && it.learners.isEmpty() && it.voters.all(view::isUp) }
        while (!isFull) {
            val (range, move) = bestMove(movable.filter { it.id !in plans }) ?: return
            start(range, move)
        }
    }

    /** Looks at the pair of nodes with the largest difference first. */
    private fun bestMove(ranges: List<RangeView>): Pair<RangeView, Move>? {
        val lightest = ranges.minOfOrNull { it.weight } ?: return null
        val nodes = view.nodes.keys.filter(view::isTarget).sorted()
        val sources = nodes.filterNot(::isSource)
        val targets = nodes.filterNot(::isReceiving)
        val pairs = sources.flatMap { from -> targets.map { to -> from to to } }
            .filter { (from, to) -> loads.getValue(from) - loads.getValue(to) > lightest + toleratedDifference(loads.getValue(from)) }
            .sortedByDescending { (from, to) -> loads.getValue(from) - loads.getValue(to) }

        for ((from, to) in pairs) {
            val candidates = ranges.filter { from in it.voters && to !in it.voters && to !in it.tooSlow }
            val range = bestToMove(candidates, loads.getValue(from), loads.getValue(to)) ?: continue

            return range to Move(from, to)
        }

        return null
    }
}
