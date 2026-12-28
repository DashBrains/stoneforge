package com.dashbrains.stoneforge.raft

import io.microraft.MembershipChangeMode
import io.microraft.RaftEndpoint
import io.microraft.model.groupop.UpdateRaftGroupMembersOp.UpdateRaftGroupMembersOpBuilder
import io.microraft.model.impl.DefaultRaftModelFactory

/** Makes MicroRaft log a change of the members as a [LogOperation], so that it is stored and sent like any other entry. */
internal class LogModelFactory : DefaultRaftModelFactory() {

    override fun createUpdateRaftGroupMembersOpBuilder(): UpdateRaftGroupMembersOpBuilder = MembersChangeBuilder()

    /** MicroRaft sets everything before it calls [build]. */
    private class MembersChangeBuilder : UpdateRaftGroupMembersOpBuilder {
        private lateinit var members: Collection<RaftEndpoint>
        private lateinit var votingMembers: Collection<RaftEndpoint>
        private lateinit var replica: ReplicaId
        private lateinit var kind: MembershipChangeMode

        override fun setMembers(members: Collection<RaftEndpoint>) = apply { this.members = members }

        override fun setVotingMembers(votingMembers: Collection<RaftEndpoint>) = apply { this.votingMembers = votingMembers }

        override fun setEndpoint(endpoint: RaftEndpoint) = apply { replica = endpoint.asReplica }

        override fun setMode(mode: MembershipChangeMode) = apply { kind = mode }

        override fun build() = LogOperation.MembersChange(groupMembersOf(members, votingMembers), replica, kind)
    }
}
