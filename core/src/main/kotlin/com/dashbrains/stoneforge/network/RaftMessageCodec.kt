package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.network.proto.AppendFailure
import com.dashbrains.stoneforge.network.proto.AppendRequest
import com.dashbrains.stoneforge.network.proto.AppendSuccess
import com.dashbrains.stoneforge.network.proto.ElectionRequest
import com.dashbrains.stoneforge.network.proto.ElectionResponse
import com.dashbrains.stoneforge.network.proto.RaftContent
import com.dashbrains.stoneforge.network.proto.SnapshotRequest
import com.dashbrains.stoneforge.network.proto.SnapshotResponse
import com.dashbrains.stoneforge.raft.LogOperation
import com.dashbrains.stoneforge.raft.LogRecordCodec
import com.dashbrains.stoneforge.raft.ReplicaId
import com.dashbrains.stoneforge.raft.SnapshotContent
import com.dashbrains.stoneforge.raft.asReplica
import com.dashbrains.stoneforge.raft.raftGroupId
import com.dashbrains.stoneforge.raft.toRecord
import com.dashbrains.stoneforge.raft.toView
import com.google.protobuf.InvalidProtocolBufferException
import com.google.protobuf.UnsafeByteOperations
import io.microraft.model.impl.DefaultRaftModelFactory
import io.microraft.model.message.AppendEntriesFailureResponse
import io.microraft.model.message.AppendEntriesRequest
import io.microraft.model.message.AppendEntriesSuccessResponse
import io.microraft.model.message.InstallSnapshotRequest
import io.microraft.model.message.InstallSnapshotResponse
import io.microraft.model.message.PreVoteRequest
import io.microraft.model.message.PreVoteResponse
import io.microraft.model.message.RaftMessage
import io.microraft.model.message.TriggerLeaderElectionRequest
import io.microraft.model.message.VoteRequest
import io.microraft.model.message.VoteResponse

/** Converts MicroRaft's messages, which have no network format of their own. */
internal object RaftMessageCodec {

    private val models = DefaultRaftModelFactory()

    fun encode(message: RaftMessage, receiver: Long): RaftContent {
        val encoded = RaftContent.newBuilder()
            .setTerm(message.term)
            .setSenderNumber(message.sender.asReplica.number)
            .setReceiverNumber(receiver)

        when (message) {
            is AppendEntriesRequest -> encoded.setAppendRequest(encodeAppend(message))
            is AppendEntriesSuccessResponse -> encoded.setAppendSuccess(
                AppendSuccess.newBuilder()
                    .setLastLogIndex(message.lastLogIndex)
                    .setQuerySequenceNumber(message.querySequenceNumber)
                    .setFlowControlSequenceNumber(message.flowControlSequenceNumber),
            )
            is AppendEntriesFailureResponse -> encoded.setAppendFailure(
                AppendFailure.newBuilder()
                    .setExpectedNextIndex(message.expectedNextIndex)
                    .setQuerySequenceNumber(message.querySequenceNumber)
                    .setFlowControlSequenceNumber(message.flowControlSequenceNumber),
            )
            is InstallSnapshotRequest -> encoded.setSnapshotRequest(encodeSnapshot(message))
            is InstallSnapshotResponse -> encoded.setSnapshotResponse(
                SnapshotResponse.newBuilder()
                    .setSnapshotIndex(message.snapshotIndex)
                    .setRequestedChunkIndex(message.requestedSnapshotChunkIndex)
                    .setQuerySequenceNumber(message.querySequenceNumber)
                    .setFlowControlSequenceNumber(message.flowControlSequenceNumber),
            )
            is PreVoteRequest -> encoded.setPreVoteRequest(electionRequest(message.lastLogTerm, message.lastLogIndex))
            is PreVoteResponse -> encoded.setPreVoteResponse(ElectionResponse.newBuilder().setGranted(message.isGranted))
            is VoteRequest ->
                encoded.setVoteRequest(electionRequest(message.lastLogTerm, message.lastLogIndex).setSticky(message.isSticky))
            is VoteResponse -> encoded.setVoteResponse(ElectionResponse.newBuilder().setGranted(message.isGranted))
            is TriggerLeaderElectionRequest ->
                encoded.setTriggerElection(electionRequest(message.lastLogTerm, message.lastLogIndex))
            else -> error("no network format for ${message.javaClass.name}")
        }

        return encoded.build()
    }

    fun decode(from: String, rangeId: Long, content: RaftContent): RaftMessage {
        val groupId = raftGroupId(rangeId)
        val sender = ReplicaId(from, content.senderNumber)
        val term = content.term

        return when (content.messageCase) {
            RaftContent.MessageCase.APPEND_REQUEST -> decodeAppend(groupId, sender, term, content.appendRequest)
            RaftContent.MessageCase.APPEND_SUCCESS -> models.createAppendEntriesSuccessResponseBuilder()
                .setGroupId(groupId)
                .setSender(sender)
                .setTerm(term)
                .setLastLogIndex(content.appendSuccess.lastLogIndex)
                .setQuerySequenceNumber(content.appendSuccess.querySequenceNumber)
                .setFlowControlSequenceNumber(content.appendSuccess.flowControlSequenceNumber)
                .build()
            RaftContent.MessageCase.APPEND_FAILURE -> models.createAppendEntriesFailureResponseBuilder()
                .setGroupId(groupId)
                .setSender(sender)
                .setTerm(term)
                .setExpectedNextIndex(content.appendFailure.expectedNextIndex)
                .setQuerySequenceNumber(content.appendFailure.querySequenceNumber)
                .setFlowControlSequenceNumber(content.appendFailure.flowControlSequenceNumber)
                .build()
            RaftContent.MessageCase.SNAPSHOT_REQUEST -> decodeSnapshot(groupId, sender, term, content.snapshotRequest)
            RaftContent.MessageCase.SNAPSHOT_RESPONSE -> models.createInstallSnapshotResponseBuilder()
                .setGroupId(groupId)
                .setSender(sender)
                .setTerm(term)
                .setSnapshotIndex(content.snapshotResponse.snapshotIndex)
                .setRequestedSnapshotChunkIndex(content.snapshotResponse.requestedChunkIndex)
                .setQuerySequenceNumber(content.snapshotResponse.querySequenceNumber)
                .setFlowControlSequenceNumber(content.snapshotResponse.flowControlSequenceNumber)
                .build()
            RaftContent.MessageCase.PRE_VOTE_REQUEST -> models.createPreVoteRequestBuilder()
                .setGroupId(groupId)
                .setSender(sender)
                .setTerm(term)
                .setLastLogTerm(content.preVoteRequest.lastLogTerm)
                .setLastLogIndex(content.preVoteRequest.lastLogIndex)
                .build()
            RaftContent.MessageCase.PRE_VOTE_RESPONSE -> models.createPreVoteResponseBuilder()
                .setGroupId(groupId)
                .setSender(sender)
                .setTerm(term)
                .setGranted(content.preVoteResponse.granted)
                .build()
            RaftContent.MessageCase.VOTE_REQUEST -> models.createVoteRequestBuilder()
                .setGroupId(groupId)
                .setSender(sender)
                .setTerm(term)
                .setLastLogTerm(content.voteRequest.lastLogTerm)
                .setLastLogIndex(content.voteRequest.lastLogIndex)
                .setSticky(content.voteRequest.sticky)
                .build()
            RaftContent.MessageCase.VOTE_RESPONSE -> models.createVoteResponseBuilder()
                .setGroupId(groupId)
                .setSender(sender)
                .setTerm(term)
                .setGranted(content.voteResponse.granted)
                .build()
            RaftContent.MessageCase.TRIGGER_ELECTION -> models.createTriggerLeaderElectionRequestBuilder()
                .setGroupId(groupId)
                .setSender(sender)
                .setTerm(term)
                .setLastLogTerm(content.triggerElection.lastLogTerm)
                .setLastLogIndex(content.triggerElection.lastLogIndex)
                .build()
            RaftContent.MessageCase.MESSAGE_NOT_SET, null -> throw IllegalArgumentException("unknown Raft message from $from")
        }
    }

    private fun electionRequest(lastLogTerm: Int, lastLogIndex: Long) =
        ElectionRequest.newBuilder().setLastLogTerm(lastLogTerm).setLastLogIndex(lastLogIndex)

    private fun encodeAppend(request: AppendEntriesRequest) = AppendRequest.newBuilder()
        .setPreviousLogTerm(request.previousLogTerm)
        .setPreviousLogIndex(request.previousLogIndex)
        .setCommitIndex(request.commitIndex)
        .addAllEntries(request.logEntries.map { UnsafeByteOperations.unsafeWrap(LogRecordCodec.encode(it.term, it.operation as LogOperation)) })
        .setQuerySequenceNumber(request.querySequenceNumber)
        .setFlowControlSequenceNumber(request.flowControlSequenceNumber)

    private fun decodeAppend(groupId: String, sender: ReplicaId, term: Int, request: AppendRequest): AppendEntriesRequest {
        val entries = request.entriesList.mapIndexed { position, record ->
            val entry = try {
                LogRecordCodec.decodeAndKeep(record.toByteArray())
            } catch (damaged: InvalidProtocolBufferException) {
                throw IllegalArgumentException("a log entry is not readable", damaged)
            }

            models.createLogEntryBuilder()
                .setIndex(request.previousLogIndex + 1 + position)
                .setTerm(entry.term)
                .setOperation(entry.operation)
                .build()
        }

        return models.createAppendEntriesRequestBuilder()
            .setGroupId(groupId)
            .setSender(sender)
            .setTerm(term)
            .setPreviousLogTerm(request.previousLogTerm)
            .setPreviousLogIndex(request.previousLogIndex)
            .setCommitIndex(request.commitIndex)
            .setLogEntries(entries)
            .setQuerySequenceNumber(request.querySequenceNumber)
            .setFlowControlSequenceNumber(request.flowControlSequenceNumber)
            .build()
    }

    private fun encodeSnapshot(request: InstallSnapshotRequest) = SnapshotRequest.newBuilder()
        .setSenderIsLeader(request.isSenderLeader)
        .setSnapshotTerm(request.snapshotTerm)
        .setSnapshotIndex(request.snapshotIndex)
        .setChunkCount(request.totalSnapshotChunkCount)
        .setHasChunk(request.snapshotChunk != null)
        .addAllSnapshottedMembers(request.snapshottedMembers.map { it.asReplica.toRecord() })
        .setMembers(request.groupMembersView.toRecord())
        .setMembersIndex(request.groupMembersView.logIndex)
        .setQuerySequenceNumber(request.querySequenceNumber)
        .setFlowControlSequenceNumber(request.flowControlSequenceNumber)

    private fun decodeSnapshot(groupId: String, sender: ReplicaId, term: Int, request: SnapshotRequest): InstallSnapshotRequest {
        val members = request.members.toView(request.membersIndex)
        val chunk = if (request.hasChunk) {
            models.createSnapshotChunkBuilder()
                .setIndex(request.snapshotIndex)
                .setTerm(request.snapshotTerm)
                .setOperation(SnapshotContent.AppliedData)
                .setSnapshotChunkIndex(0)
                .setSnapshotChunkCount(request.chunkCount)
                .setGroupMembersView(members)
                .build()
        } else {
            null
        }

        return models.createInstallSnapshotRequestBuilder()
            .setGroupId(groupId)
            .setSender(sender)
            .setTerm(term)
            .setSenderLeader(request.senderIsLeader)
            .setSnapshotTerm(request.snapshotTerm)
            .setSnapshotIndex(request.snapshotIndex)
            .setTotalSnapshotChunkCount(request.chunkCount)
            .setSnapshotChunk(chunk)
            .setSnapshottedMembers(request.snapshottedMembersList.map(ReplicaId::of))
            .setGroupMembersView(members)
            .setQuerySequenceNumber(request.querySequenceNumber)
            .setFlowControlSequenceNumber(request.flowControlSequenceNumber)
            .build()
    }
}
