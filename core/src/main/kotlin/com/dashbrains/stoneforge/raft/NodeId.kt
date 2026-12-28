package com.dashbrains.stoneforge.raft

import io.microraft.RaftEndpoint

/** A member of a Raft group. The list of nodes says where to find it. */
internal data class NodeId(val value: String) : RaftEndpoint {

    override fun getId(): Any = value

    override fun toString(): String = value
}

internal val RaftEndpoint.nodeId: String get() = id as String
