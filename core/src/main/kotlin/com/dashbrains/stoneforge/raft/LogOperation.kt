package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.storage.GroupMembers
import io.microraft.MembershipChangeMode
import io.microraft.RaftEndpoint
import io.microraft.model.groupop.UpdateRaftGroupMembersOp

/** An operation stored in the replicated log. */
internal sealed interface LogOperation {

    /** What a caller asks for. It has no effect if the range no longer holds all [keys] when it is applied. */
    sealed interface Change : LogOperation {
        val keys: List<Bytes>
    }

    data class ApplyWrite(val write: Write) : Change {
        /**
         * The encoded entry, from its way into the log until it is applied. The log keeps the operation for much
         * longer, and would otherwise hold everything twice. It only saves work, so any thread may find it missing.
         */
        var record: EncodedRecord? = null

        override val keys: List<Bytes> get() = write.keys
    }

    /** Cuts the range at [key], unless it starts there. The new range [newRangeId] takes over the keys from there on. */
    data class Split(val key: Bytes, val newRangeId: Long) : Change {
        override val keys: List<Bytes> get() = listOf(key)
    }

    /** Changes the part of [nodeId] and leaves [result] as the members of the range. MicroRaft makes it and applies it by itself. */
    data class MembersChange(val result: GroupMembers, val nodeId: String, val kind: MembershipChangeMode) : LogOperation, UpdateRaftGroupMembersOp {
        override fun getMembers(): Collection<RaftEndpoint> = result.endpoints

        override fun getVotingMembers(): Collection<RaftEndpoint> = result.votingEndpoints

        override fun getEndpoint(): RaftEndpoint = NodeId(nodeId)

        override fun getMode(): MembershipChangeMode = kind
    }

    /** Committed by each new leader so that it knows how far the log is committed. */
    data object NewTerm : LogOperation
}

/** What became of a [LogOperation.Change] in the log. It is the same on every node. */
internal sealed interface ChangeResult {
    /** A split that is done has the result [WriteResult.Applied]. */
    data class Done(val result: WriteResult) : ChangeResult

    /** The change had no effect, because the range no longer holds one of its keys. */
    data object KeysMoved : ChangeResult
}

/** Shows only up to which entry the log is applied. MicroRaft adds that to every answer. It never enters the log. */
internal data object AppliedIndexQuery
