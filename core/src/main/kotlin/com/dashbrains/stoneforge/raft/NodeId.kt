package com.dashbrains.stoneforge.raft

import io.microraft.RaftEndpoint

internal data class NodeId(val value: String) : RaftEndpoint {
    override fun getId(): Any = value

    override fun toString(): String = value
}

internal val RaftEndpoint.nodeId: String get() = id as String
