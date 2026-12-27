package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.raft.proto.MembersRecord
import com.dashbrains.stoneforge.storage.GroupMembers
import io.microraft.RaftEndpoint
import io.microraft.model.impl.DefaultRaftModelFactory
import io.microraft.model.log.RaftGroupMembersView
import io.microraft.report.RaftGroupMembers

private val models = DefaultRaftModelFactory()

internal fun groupMembersOf(members: Collection<RaftEndpoint>, votingMembers: Collection<RaftEndpoint>) =
    GroupMembers(members.associate { it.nodeId to (it as NodeId).address }, votingMembers.mapTo(linkedSetOf()) { it.nodeId })

internal fun RaftGroupMembers.toGroupMembers(): GroupMembers = groupMembersOf(members, votingMembers)

internal fun RaftGroupMembersView.toGroupMembers(): GroupMembers = groupMembersOf(members, votingMembers)

internal fun RaftGroupMembersView.toRecord(): MembersRecord = toGroupMembers().toRecord()

internal fun MembersRecord.toView(logIndex: Long): RaftGroupMembersView = GroupMembers.of(this).toView(logIndex)

internal fun GroupMembers.toView(logIndex: Long): RaftGroupMembersView = models.createRaftGroupMembersViewBuilder()
    .setLogIndex(logIndex)
    .setMembers(endpoints)
    .setVotingMembers(votingEndpoints)
    .build()

internal val GroupMembers.endpoints: List<NodeId> get() = addresses.map { (id, address) -> NodeId(id, address) }

internal val GroupMembers.votingEndpoints: List<NodeId> get() = endpoints.filter { it.value in voting }
