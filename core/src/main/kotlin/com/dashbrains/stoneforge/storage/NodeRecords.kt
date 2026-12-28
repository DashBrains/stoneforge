package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Condition
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.raft.proto.ClusterNodeRecord

private const val PREFIX = "node/"

/** The first key after all that start with the prefix. */
private const val PREFIX_END = "node0"

/** How the nodes are stored in [KeyRange.CLUSTER], one record for each. */
internal object NodeRecords {

    /** Reads the list from the data of [KeyRange.CLUSTER]. The caller must not overlap a change of the data. */
    fun read(state: AppliedState): NodeList {
        val scan = Scan(Bytes.ofUtf8(PREFIX), Bytes.ofUtf8(PREFIX_END), limit = Int.MAX_VALUE)
        val nodes = state.scan(scan, maxBytes = Int.MAX_VALUE).entries.map { ClusterNode.of(ClusterNodeRecord.parseFrom(it.value.toByteArray())) }

        return NodeList(state.appliedIndex, nodes.associateBy(ClusterNode::id))
    }

    /** A write of [node] conditional on its old record and the records it counts on. */
    fun replace(before: ClusterNode?, node: ClusterNode, keep: List<ClusterNode> = emptyList()): Write {
        val key = keyOf(node.id)
        val conditions = listOf(Condition(key, before?.toBytes())) + keep.map { Condition(keyOf(it.id), it.toBytes()) }

        return Write(listOf(Mutation.Put(key, node.toBytes())), conditions)
    }

    private fun keyOf(id: String) = Bytes.ofUtf8(PREFIX + id)

    private fun ClusterNode.toBytes() = Bytes.of(toRecord().toByteArray())
}
