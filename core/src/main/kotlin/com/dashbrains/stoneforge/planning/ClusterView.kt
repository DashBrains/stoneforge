package com.dashbrains.stoneforge.planning

import com.dashbrains.stoneforge.raft.MembersPlan
import com.dashbrains.stoneforge.raft.Move
import com.dashbrains.stoneforge.raft.Removal
import com.dashbrains.stoneforge.raft.Replacement
import com.dashbrains.stoneforge.storage.NodeState

internal enum class NodeHealth {
    /** It answers and has reported its ranges. */
    UP,

    /** It is out of reach or has just started. It may come back at any moment, so nothing happens because of it. */
    DOWN,

    /** It has been out of reach for so long that its copies are replaced. */
    LOST,
}

/** A node that belongs to the cluster. */
internal data class NodeView(val state: NodeState, val health: NodeHealth) {
    val isUp: Boolean get() = health == NodeHealth.UP

    val isLeaving: Boolean get() = state == NodeState.LEAVING

    /** Whether the node may get more data. */
    val isTarget: Boolean get() = isUp && state == NodeState.ACTIVE
}

/** What the planning node has heard of one range. */
internal data class RangeView(
    val id: Long,
    val voters: Set<String>,
    val learners: Set<String> = emptySet(),
    /** Is `null` until a member has measured the range. */
    val sizeBytes: Long? = 0,
    /** Those of the [learners] that have waited so long that no other node can still be adding them. */
    val abandoned: Set<String> = emptySet(),
    /** The nodes that took too long to copy the range. Another node comes first, and a move for the balance never goes to them. */
    val tooSlow: Set<String> = emptySet(),
    /** Whether the last change of the range failed a moment ago. */
    val isSetAside: Boolean = false,
) {
    val members: Set<String> get() = voters + learners

    /** The nodes that keep the range once the running [plan] is done. */
    fun membersAfter(plan: MembersPlan?): Set<String> = when (plan) {
        null -> members
        is Move -> members - plan.from + plan.to
        is Replacement -> members - setOfNotNull(plan.old) + plan.new
        is Removal -> members - plan.node
    }
}

/** What the planning node knows about the cluster at one moment. It has no time in it, so the same view always leads to the same plans. */
internal data class ClusterView(
    /** How many voters a complete range has. */
    val voterCount: Int,
    val nodes: Map<String, NodeView>,
    val ranges: List<RangeView>,
    /** The changes that are under way, by the IDs of their ranges. */
    val running: Map<Long, MembersPlan> = emptyMap(),
) {
    /** A member that no longer belongs to the cluster never comes back. */
    fun healthOf(nodeId: String): NodeHealth = nodes[nodeId]?.health ?: NodeHealth.LOST

    fun isUp(nodeId: String): Boolean = healthOf(nodeId) == NodeHealth.UP

    fun isTarget(nodeId: String): Boolean = nodes[nodeId]?.isTarget == true

    fun isLeaving(nodeId: String): Boolean = nodes[nodeId]?.isLeaving == true

    /** Whether enough voters answer to change the members of the range. */
    fun hasMajority(range: RangeView): Boolean = range.voters.count(::isUp) > range.voters.size / 2

    /**
     * Whether the planning node reaches more than half of the nodes, itself included. Otherwise it is more likely cut off itself. A
     * lost node that leaves does not count, because an operator has said that it is gone.
     */
    val reachesMajority: Boolean get() = nodes.values.filterNot { it.isLeaving && it.health == NodeHealth.LOST }.let { it.count(NodeView::isUp) > it.size / 2 }
}
