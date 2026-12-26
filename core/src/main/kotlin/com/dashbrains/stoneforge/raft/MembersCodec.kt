package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.raft.proto.MembersRecord
import io.microraft.model.impl.DefaultRaftModelFactory
import io.microraft.model.log.RaftGroupMembersView

private val models = DefaultRaftModelFactory()

internal fun RaftGroupMembersView.toRecord(): MembersRecord = MembersRecord.newBuilder()
    .addAllMembers(members.map { it.nodeId })
    .addAllVotingMembers(votingMembers.map { it.nodeId })
    .build()

internal fun MembersRecord.toView(logIndex: Long): RaftGroupMembersView = models.createRaftGroupMembersViewBuilder()
    .setLogIndex(logIndex)
    .setMembers(membersList.map(::NodeId))
    .setVotingMembers(votingMembersList.map(::NodeId))
    .build()
