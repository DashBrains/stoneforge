package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.raft.proto.ReplicaRecord
import io.microraft.RaftEndpoint

/**
 * A member of a Raft group, which is one replica of the node [nodeId]. A node that leaves a range and comes back
 * later has another [number], because its new replica has forgotten what the earlier one confirmed and how it voted.
 * The members that a range starts with have the number 0. A later member gets one that is higher than the index of
 * every change of the members before it.
 *
 * Only Raft tells replicas of a node apart. Everything else finds the node by its ID, and the node has at most one of them.
 */
internal data class ReplicaId(val nodeId: String, val number: Long) : RaftEndpoint {

    /** MicroRaft shows it in its logs. */
    override fun getId(): Any = toString()

    override fun toString(): String = if (number == 0L) nodeId else "$nodeId#$number"

    fun toRecord(isVoting: Boolean = false): ReplicaRecord =
        ReplicaRecord.newBuilder().setNodeId(nodeId).setNumber(number).setIsVoting(isVoting).build()

    companion object {
        fun of(record: ReplicaRecord) = ReplicaId(record.nodeId, record.number)
    }
}

internal val RaftEndpoint.asReplica: ReplicaId get() = this as ReplicaId

internal val RaftEndpoint.nodeId: String get() = asReplica.nodeId
