package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.storage.StatePart
import io.microraft.model.message.RaftMessage

/** What replicas send each other. Any message can be lost, repeated, delayed or reordered. */
internal sealed interface ReplicaMessage {
    data class Raft(val message: RaftMessage) : ReplicaMessage

    /** Asks for the part of the receiver's data that starts at [start]. An empty key starts a new transfer. */
    data class DataRequest(val transferId: Long, val start: Bytes) : ReplicaMessage

    /** All parts of one transfer show the data as it was after the entry at [appliedIndex]. */
    data class Data(val transferId: Long, val appliedIndex: Long, val start: Bytes, val part: StatePart) : ReplicaMessage

    /** The sender dropped the transfer, so it has to start over. */
    data class DataExpired(val transferId: Long) : ReplicaMessage
}

internal fun interface ReplicaTransport {
    fun send(target: String, message: ReplicaMessage)
}
