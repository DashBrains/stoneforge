package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.storage.StatePart
import io.microraft.model.message.RaftMessage

/** What replicas send each other. Any message except a [WriteRequest] can be repeated. All can be lost, delayed or reordered. */
internal sealed interface ReplicaMessage {
    data class Raft(val message: RaftMessage) : ReplicaMessage

    /** Asks for the part of the receiver's data that starts at [start]. An empty key starts a new transfer. */
    data class DataRequest(val transferId: Long, val start: Bytes) : ReplicaMessage

    /** All parts of one transfer show the data as it was after the entry at [appliedIndex]. */
    data class Data(val transferId: Long, val appliedIndex: Long, val start: Bytes, val part: StatePart) : ReplicaMessage

    /** The sender dropped the transfer, so it has to start over. */
    data class DataExpired(val transferId: Long) : ReplicaMessage

    /** Part of a call that one node passes to the leader. The answer repeats the [callId] of the request. */
    sealed interface Call : ReplicaMessage {
        val callId: Long
    }

    /** Asks the leader to replicate [write]. The leader would apply a repeated request twice. */
    data class WriteRequest(override val callId: Long, val write: Write) : Call

    data class WriteAnswer(override val callId: Long, val result: WriteResult) : Call

    /** Asks the leader up to which log entry a node must have applied the log to see every acknowledged write. */
    data class ReadIndexRequest(override val callId: Long) : Call

    data class ReadIndex(override val callId: Long, val index: Long) : Call

    /** The receiver of the request does not lead, or it failed. A write that [hadNoEffect] can be sent again. */
    data class CallFailed(override val callId: Long, val hadNoEffect: Boolean) : Call
}

internal fun interface ReplicaTransport {
    /** Returns false if the message will certainly not arrive. It must never deliver a [ReplicaMessage.WriteRequest] twice. */
    fun send(target: String, message: ReplicaMessage): Boolean
}
