package com.dashbrains.stoneforge.planning

import com.dashbrains.stoneforge.raft.LeaderView
import com.dashbrains.stoneforge.raft.MembersPlan
import com.dashbrains.stoneforge.raft.MembersStep
import com.dashbrains.stoneforge.raft.Move
import com.dashbrains.stoneforge.raft.Removal
import java.util.Random
import kotlin.test.assertTrue

/** The members of the ranges of a random cluster, without Raft, network and data. The plans take their real steps in it. */
internal class PlanningModel(private val random: Random, private val voterCount: Int) {
    val nodes = mutableMapOf<String, NodeView>()
    val ranges = mutableMapOf<Long, RangeView>()
    val running = mutableMapOf<Long, MembersPlan>()

    /** The learners that have the whole data, by range. */
    private val caughtUp = mutableSetOf<Pair<Long, String>>()
    private val setAside = mutableSetOf<Long>()

    val view: ClusterView
        get() = ClusterView(
            voterCount, nodes.toMap(),
            ranges.values.map { range ->
                range.copy(abandoned = range.learners.filterTo(mutableSetOf()) { running[range.id]?.newNode != it }, isSetAside = range.id in setAside)
            },
            running.toMap(),
        )

    val isIdle: Boolean get() = running.isEmpty() && setAside.isEmpty() && planChanges(view).isEmpty()

    fun plan() {
        giveUpHopelessChanges()

        for (change in planChanges(view)) {
            val isSurplus = (change.plan as? Removal)?.let { it.node in ranges.getValue(change.rangeId).voters && !it.isLost } == true
            assertTrue(!isSurplus || ranges.getValue(change.rangeId).voters.all { nodes.getValue(it).isUp }, "$change starts while a voter is down")
            assertTrue(running.put(change.rangeId, change.plan) == null, "two changes run in range ${change.rangeId}")
        }
        setAside.clear()

        assertTrue(running.size <= MAX_RUNNING_CHANGES, "$running")
        assertTrue(running.values.mapNotNull { it.newNode }.let { it.size == it.toSet().size }, "two ranges go to one node: $running")
        assertTrue(running.values.filterIsInstance<Move>().map { it.from }.let { it.size == it.toSet().size }, "two ranges leave one node: $running")
    }

    /** Takes one step of a random change, or lets a random learner get the data. */
    fun goOn() {
        val learners = ranges.values.flatMap { range -> range.learners.filter { nodes.getValue(it).isUp }.map { range.id to it } }
        if (learners.isNotEmpty() && random.nextInt(3) == 0) caughtUp += learners.pick()
        giveUpHopelessChanges()
        if (running.isEmpty()) return

        val (rangeId, plan) = running.entries.toList().pick()
        val range = ranges.getValue(rangeId)
        if (!view.hasMajority(range)) return

        val before = copiesOf(range, plan)
        val after = when (val step = plan.nextStep(leaderViewOf(range))) {
            is MembersStep.AddLearner -> range.copy(learners = range.learners + step.nodeId).also { assertTrue(step.nodeId !in range.members, "$step twice in $range") }
            is MembersStep.Promote -> range.copy(voters = range.voters + step.nodeId, learners = range.learners - step.nodeId)
                .also { assertTrue(rangeId to step.nodeId in caughtUp && step.nodeId in range.learners, "$step without the data of $range") }
            is MembersStep.Remove -> range.copy(voters = range.voters - step.nodeId, learners = range.learners - step.nodeId).also { caughtUp -= rangeId to step.nodeId }
            is MembersStep.Wait -> range
            is MembersStep.Refused -> range.also {
                running -= rangeId
                setAside += rangeId
            }
            is MembersStep.Done -> range.also { running -= rangeId }
        }
        val left = copiesOf(after, plan)
        assertTrue(left >= minOf(before, voterCount), "$plan leaves $left of $before copies: $after with $nodes")
        ranges[rangeId] = after
    }

    private fun giveUpHopelessChanges() {
        val current = view
        running.entries.removeIf { (rangeId, plan) -> current.obstacleTo(plan, ranges.getValue(rangeId)) != null }
    }

    /** The new range gets the members in the middle of a change. The change goes on in the old range only. */
    fun split(newId: Long) {
        val old = ranges.values.toList().pick()
        ranges[old.id] = old.copy(sizeBytes = checkNotNull(old.sizeBytes) / 2)
        ranges[newId] = old.copy(id = newId, sizeBytes = checkNotNull(old.sizeBytes) / 2)
        caughtUp += caughtUp.filter { it.first == old.id }.map { newId to it.second }
    }

    fun setHealth(id: String, health: NodeHealth) {
        nodes[id] = nodes.getValue(id).copy(health = health)
    }

    /** Whether every range would still have a majority, and the planning node one of the nodes, without the node [id]. */
    fun canLose(id: String): Boolean {
        val without = view.copy(nodes = nodes + (id to nodes.getValue(id).copy(health = NodeHealth.DOWN)))

        return without.reachesMajority && without.ranges.all(without::hasMajority)
    }

    /**
     * The copies that a change must not make fewer. A copy on a node that is only down counts, because it can come back at any
     * moment. Of the learners, only the new node of the [plan] counts, once it has the data.
     */
    private fun copiesOf(range: RangeView, plan: MembersPlan): Int =
        range.members.count { !isLost(it) && (it in range.voters || it == plan.newNode && range.id to it in caughtUp) }

    private fun isLost(id: String) = nodes.getValue(id).health == NodeHealth.LOST

    private fun leaderViewOf(range: RangeView): LeaderView {
        val answering = range.members.filterTo(mutableSetOf()) { nodes.getValue(it).isUp }

        return LeaderView(
            range.members, range.voters, voterCount,
            caughtUp = answering.filterTo(mutableSetOf()) { it in range.voters || range.id to it in caughtUp },
            answering, splitsApplied = answering, end = null,
        )
    }

    fun <T> List<T>.pick(): T = this[random.nextInt(size)]
}
