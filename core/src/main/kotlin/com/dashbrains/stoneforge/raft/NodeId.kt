package com.dashbrains.stoneforge.raft

import io.microraft.RaftEndpoint
import java.net.InetSocketAddress

/**
 * A member of a Raft group. MicroRaft keeps and passes on the object it was given, so the address travels
 * with the ID. Only the ID counts when two of them are compared.
 */
internal class NodeId(val value: String, address: InetSocketAddress? = null) : RaftEndpoint {

    /** `null` if unknown. Never resolved, so that it is the same on the node that was told it and on those that read it from the log. */
    val address: InetSocketAddress? = address?.let { InetSocketAddress.createUnresolved(it.hostString, it.port) }

    override fun getId(): Any = value

    override fun equals(other: Any?): Boolean = other is NodeId && other.value == value

    override fun hashCode(): Int = value.hashCode()

    override fun toString(): String = value
}

internal val RaftEndpoint.nodeId: String get() = id as String
