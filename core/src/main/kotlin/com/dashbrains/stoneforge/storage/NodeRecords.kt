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

    /** A write of [node] that has no effect unless its record still is [before]. */
    fun replace(before: ClusterNode?, node: ClusterNode): Write {
        val key = Bytes.ofUtf8(PREFIX + node.id)

        return Write(listOf(Mutation.Put(key, node.toBytes())), listOf(Condition(key, before?.toBytes())))
    }

    private fun ClusterNode.toBytes() = Bytes.of(toRecord().toByteArray())
}
