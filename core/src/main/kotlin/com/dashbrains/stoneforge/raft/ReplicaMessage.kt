package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.range.RangeHolding
import com.dashbrains.stoneforge.storage.StatePart
import io.microraft.model.message.RaftMessage

/** What replicas send each other. Any message except a [ChangeRequest] can be repeated. All can be lost, delayed or reordered. */
internal sealed interface ReplicaMessage {
    data class Raft(val message: RaftMessage) : ReplicaMessage

    /** A node-level message. Each part of a report can travel in a separate envelope. */
    data class Holdings(
        val incarnation: Long,
        val revision: Long,
        val part: Int,
        val parts: Int,
        val full: Boolean,
        val reports: List<RangeHolding>,
        val removed: Set<Long> = emptySet(),
    ) : ReplicaMessage

    data class HoldingsAck(val incarnation: Long, val revision: Long) : ReplicaMessage

    /**
     * Asks for the part of the receiver's data that starts at [start]. An empty key starts a new
     * transfer. The answers cover the keys up to [end], also if the receiver has cut its range before.
     * With [onlyFirstRange], the ranges that the receiver has cut off come without their data.
     */
    data class DataRequest(val transferId: Long, val start: Bytes, val end: Bytes?, val onlyFirstRange: Boolean = false) : ReplicaMessage

    /**
     * All parts with the same [viewId] show the data as it was at one moment. A sender that restarted
     * can answer a repeated request for the same transfer with newer data. The [viewId] is then another one.
     */
    data class Data(val transferId: Long, val viewId: Long, val start: Bytes, val part: StatePart) : ReplicaMessage

    /** The sender does not have the data of this transfer, so the receiver has to start over. */
    data class DataExpired(val transferId: Long) : ReplicaMessage

    /** Part of a call that one node passes to the leader. The answer repeats the [callId] of the request. */
    sealed interface Call : ReplicaMessage {
        val callId: Long
    }

    /** Asks the leader to replicate [change]. The leader would apply a repeated request twice. */
    data class ChangeRequest(override val callId: Long, val change: LogOperation.Change) : Call

    data class ChangeAnswer(override val callId: Long, val result: ChangeResult) : Call

    /** Only a leader with the same membership revision may take the next step. */
    data class ReplacementRequest(override val callId: Long, val replacement: Replacement, val membersIndex: Long) : Call

    data class ReplacementAnswer(override val callId: Long, val step: ReplacementStep) : Call

    /** Asks the leader up to which log entry a node must have applied the log to see every acknowledged write. */
    data class ReadIndexRequest(override val callId: Long) : Call

    data class ReadIndex(override val callId: Long, val index: Long) : Call

    data class ReadRequest(
        override val callId: Long,
        val consistency: Consistency,
        val ticksLeft: Int,
        val read: RangeRead,
    ) : Call

    data class ReadAnswer(override val callId: Long, val result: RangeReadResult) : Call

    data class ReadMoved(override val callId: Long) : Call

    /** The receiver of the request does not lead, or it failed. A change that [hadNoEffect] can be sent again. */
    data class CallFailed(override val callId: Long, val hadNoEffect: Boolean) : Call
}

internal fun interface ReplicaTransport {
    /** Returns the stream that accepted the message, or null if it cannot arrive. Never repeats a [ReplicaMessage.ChangeRequest]. */
    fun send(target: String, message: ReplicaMessage): PeerStream?
}

/** The identity of one outgoing stream. A reconnect always uses a new identity. */
internal class PeerStream

/** Only requests get a refusal. Answering an answer would create a loop between missing replicas. */
internal fun ReplicaMessage.refusal(): ReplicaMessage.CallFailed? = when (this) {
    is ReplicaMessage.ChangeRequest -> ReplicaMessage.CallFailed(callId, hadNoEffect = true)
    is ReplicaMessage.ReplacementRequest -> ReplicaMessage.CallFailed(callId, hadNoEffect = true)
    is ReplicaMessage.ReadIndexRequest -> ReplicaMessage.CallFailed(callId, hadNoEffect = true)
    is ReplicaMessage.ReadRequest -> ReplicaMessage.CallFailed(callId, hadNoEffect = true)
    else -> null
}
