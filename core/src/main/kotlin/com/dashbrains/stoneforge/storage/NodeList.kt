package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.raft.proto.ClusterNodeRecord
import com.dashbrains.stoneforge.raft.proto.NodeListRecord
import java.net.InetSocketAddress

/**
 * A node that belongs to the cluster or did so once. The [instanceId] is that of its data directory. It is 0 for a
 * node that was removed before it registered itself.
 */
internal data class ClusterNode(val id: String, val address: InetSocketAddress?, val instanceId: Long, val isRemoved: Boolean = false) {

    /** The same node always gives the same bytes, because a write can require them. */
    fun toRecord(): ClusterNodeRecord {
        val record = ClusterNodeRecord.newBuilder().setNodeId(id).setInstanceId(instanceId)
            .setState(if (isRemoved) ClusterNodeRecord.State.REMOVED else ClusterNodeRecord.State.ACTIVE)
        address?.let { record.setHost(it.hostString).setPort(it.port) }

        return record.build()
    }

    companion object {
        fun of(record: ClusterNodeRecord): ClusterNode {
            val isRemoved = when (record.state) {
                ClusterNodeRecord.State.ACTIVE -> false
                ClusterNodeRecord.State.REMOVED -> true
                else -> throw IllegalArgumentException("the list of nodes has a state that this version does not know")
            }

            return ClusterNode(record.nodeId, addressOf(record.host, record.port), record.instanceId, isRemoved)
        }
    }
}

/**
 * Every node that belongs to the cluster or did so once, as of the entry at [version] in the log of
 * [KeyRange.CLUSTER]. All lists with the same version are equal, wherever they come from.
 *
 * A record never disappears and never gets another instance ID, and a removed node never comes back.
 */
internal data class NodeList(val version: Long, val nodes: Map<String, ClusterNode>) {

    val activeIds: Set<String> get() = nodes.values.filterNot { it.isRemoved }.mapTo(linkedSetOf()) { it.id }

    operator fun get(id: String): ClusterNode? = nodes[id]

    /** Whether the same cluster can have had the [earlier] list before this one. */
    fun canFollow(earlier: NodeList): Boolean = version >= earlier.version && earlier.nodes.all { (id, before) ->
        val now = nodes[id]
        now != null && now.instanceId == before.instanceId && (now.isRemoved || !before.isRemoved)
    }

    fun toRecord(): NodeListRecord = NodeListRecord.newBuilder().setVersion(version).addAllNodes(nodes.values.map(ClusterNode::toRecord)).build()

    companion object {
        /** What a node knows before the first one is registered. */
        val EMPTY = NodeList(version = 0, emptyMap())

        fun of(record: NodeListRecord) = NodeList(record.version, record.nodesList.map(ClusterNode::of).associateBy(ClusterNode::id))
    }
}
