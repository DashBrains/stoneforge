package com.dashbrains.stoneforge.raft

import io.microraft.model.impl.DefaultRaftModelFactory
import io.microraft.model.log.RaftGroupMembersView
import io.microraft.model.log.SnapshotChunk
import io.microraft.model.message.InstallSnapshotRequest

private val models = DefaultRaftModelFactory()
private val nodes = listOf("n1", "n2", "n3").map { ReplicaId(it, 0) }

internal val testMembers = membersView(nodes)

internal fun membersView(nodes: List<ReplicaId>): RaftGroupMembersView =
    models.createRaftGroupMembersViewBuilder().setLogIndex(0).setMembers(nodes).setVotingMembers(nodes).build()

internal fun snapshotChunk(
    index: Long,
    term: Int,
    content: SnapshotContent = SnapshotContent.AppliedData,
    members: RaftGroupMembersView = testMembers,
): SnapshotChunk =
    models.createSnapshotChunkBuilder()
        .setIndex(index)
        .setTerm(term)
        .setOperation(content)
        .setSnapshotChunkIndex(0)
        .setSnapshotChunkCount(1)
        .setGroupMembersView(members)
        .build()

/** The message with which the leader [sender] offers its snapshot. */
internal fun snapshotOffer(sender: String, snapshotIndex: Long, term: Int, members: RaftGroupMembersView = testMembers): InstallSnapshotRequest =
    models.createInstallSnapshotRequestBuilder()
        .setGroupId(raftGroupId(1))
        .setSender(ReplicaId(sender, 0))
        .setTerm(term)
        .setSenderLeader(true)
        .setSnapshotTerm(1)
        .setSnapshotIndex(snapshotIndex)
        .setTotalSnapshotChunkCount(1)
        .setSnapshotChunk(snapshotChunk(snapshotIndex, term = 1))
        .setSnapshottedMembers(emptyList())
        .setGroupMembersView(members)
        .setQuerySequenceNumber(0)
        .setFlowControlSequenceNumber(0)
        .build()
