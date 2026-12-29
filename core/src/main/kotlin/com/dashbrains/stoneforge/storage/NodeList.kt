package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.raft.proto.ClusterNodeRecord
import com.dashbrains.stoneforge.raft.proto.NodeListRecord
import java.net.InetSocketAddress

internal enum class NodeState {
    ACTIVE,

    /** It still belongs to the cluster, but its ranges move to other nodes and it gets no new ones. */
    LEAVING,

    /** Stays forever, so that nobody uses the ID again. */
    REMOVED,
}

/**
 * A node that belongs to the cluster or did so once. The [instanceId] is that of its data directory. It is 0 for a
 * founder that an operator removes before it has registered itself.
 */
internal data class ClusterNode(val id: String, val address: InetSocketAddress?, val instanceId: Long, val state: NodeState = NodeState.ACTIVE) {
    val isRemoved: Boolean get() = state == NodeState.REMOVED

    /** Whether the node still has to say which data directory it has. */
    val isUnregistered: Boolean get() = instanceId == 0L && !isRemoved

    /** The same node always gives the same bytes, because a write can require them. */
    fun toRecord(): ClusterNodeRecord {
        val record = ClusterNodeRecord.newBuilder().setNodeId(id).setInstanceId(instanceId)
            .setState(
                when (state) {
                    NodeState.ACTIVE -> ClusterNodeRecord.State.ACTIVE
                    NodeState.LEAVING -> ClusterNodeRecord.State.LEAVING
                    NodeState.REMOVED -> ClusterNodeRecord.State.REMOVED
                },
            )
        address?.let { record.setHost(it.hostString).setPort(it.port) }

        return record.build()
    }

    companion object {
        fun of(record: ClusterNodeRecord): ClusterNode {
            val state = when (record.state) {
                ClusterNodeRecord.State.ACTIVE -> NodeState.ACTIVE
                ClusterNodeRecord.State.LEAVING -> NodeState.LEAVING
                ClusterNodeRecord.State.REMOVED -> NodeState.REMOVED
                else -> throw IllegalArgumentException("the list of nodes has a state that this version does not know")
            }

            return ClusterNode(record.nodeId, addressOf(record.host, record.port), record.instanceId, state)
        }
    }
}

/**
 * Every node that belongs to the cluster or did so once, as of the entry at [version] in the log of
 * [KeyRange.CLUSTER]. All lists with the same version are equal, wherever they come from.
 *
 * A record never disappears. Its instance ID never changes once the node has registered. Its state only goes forward in the order of [NodeState].
 */
internal data class NodeList(val version: Long, val nodes: Map<String, ClusterNode>) {

    /** The nodes that belong to the cluster, those that are leaving included. */
    val activeIds: Set<String> get() = nodes.values.filterNot { it.isRemoved }.mapTo(linkedSetOf()) { it.id }

    operator fun get(id: String): ClusterNode? = nodes[id]

    /** Whether the same cluster can have had the [earlier] list before this one. */
    fun canFollow(earlier: NodeList): Boolean = version >= earlier.version && earlier.nodes.all { (id, before) ->
        val now = nodes[id]
        now != null && (now.instanceId == before.instanceId || before.isUnregistered) && now.state >= before.state
    }

    fun toRecord(): NodeListRecord = NodeListRecord.newBuilder().setVersion(version).addAllNodes(nodes.values.map(ClusterNode::toRecord)).build()

    companion object {
        /** What a node knows before the first one is registered. */
        val EMPTY = NodeList(version = 0, emptyMap())

        fun of(record: NodeListRecord) = NodeList(record.version, record.nodesList.map(ClusterNode::of).associateBy(ClusterNode::id))
    }
}
