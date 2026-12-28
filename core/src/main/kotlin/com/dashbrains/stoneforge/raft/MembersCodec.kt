package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.raft.proto.MembersRecord
import com.dashbrains.stoneforge.storage.GroupMembers
import io.microraft.RaftEndpoint
import io.microraft.model.impl.DefaultRaftModelFactory
import io.microraft.model.log.RaftGroupMembersView
import io.microraft.report.RaftGroupMembers

private val models = DefaultRaftModelFactory()

internal fun groupMembersOf(members: Collection<RaftEndpoint>, votingMembers: Collection<RaftEndpoint>) =
    GroupMembers(members.mapTo(linkedSetOf()) { it.asReplica }, votingMembers.mapTo(linkedSetOf()) { it.asReplica })

internal fun RaftGroupMembers.toGroupMembers(): GroupMembers = groupMembersOf(members, votingMembers)

internal fun RaftGroupMembersView.toGroupMembers(): GroupMembers = groupMembersOf(members, votingMembers)

internal fun RaftGroupMembersView.toRecord(): MembersRecord = toGroupMembers().toRecord()

internal fun MembersRecord.toView(logIndex: Long): RaftGroupMembersView = GroupMembers.of(this).toView(logIndex)

internal fun GroupMembers.toView(logIndex: Long): RaftGroupMembersView = models.createRaftGroupMembersViewBuilder()
    .setLogIndex(logIndex)
    .setMembers(all)
    .setVotingMembers(voting)
    .build()
