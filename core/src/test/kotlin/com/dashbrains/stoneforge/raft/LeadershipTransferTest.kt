package com.dashbrains.stoneforge.raft

import io.microraft.RaftNodeStatus
import io.microraft.RaftRole
import io.microraft.impl.report.RaftLogStatsImpl
import io.microraft.impl.report.RaftNodeReportImpl
import io.microraft.impl.state.RaftGroupMembersState
import io.microraft.impl.state.RaftTermState
import io.microraft.model.impl.DefaultRaftModelFactory
import io.microraft.report.RaftNodeReport.RaftNodeReportReason.API_CALL
import java.util.Optional
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LeadershipTransferTest {

    private val leader = ReplicaId("leader", 0)
    private val follower = ReplicaId("follower", 0)
    private val now = 10_000L

    @Test
    fun `a follower that answered lately can miss what is on its way under load`() {
        assertTrue(report().canTransferLeadershipTo(follower, now))
        assertTrue(report(match = 1, commit = 600, lastIndex = 1_001).canTransferLeadershipTo(follower, now))
        assertFalse(report(match = 1, commit = 600, lastIndex = 1_002).canTransferLeadershipTo(follower, now))
    }

    @Test
    fun `a stale answer or a timestamp set at election cannot qualify a follower`() {
        assertFalse(report(response = now - 2_001).canTransferLeadershipTo(follower, now))
        assertFalse(report(response = now + 1).canTransferLeadershipTo(follower, now))
        assertFalse(report(match = 0, commit = 1, lastIndex = 1).canTransferLeadershipTo(follower, now))
        assertFalse(report().canTransferLeadershipTo(ReplicaId("absent", 0), now))
    }

    @Test
    fun `a follower behind the last snapshot first has to fetch data`() {
        assertTrue(report(match = 8, snapshotIndex = 8).canTransferLeadershipTo(follower, now))
        assertFalse(report(match = 7, snapshotIndex = 8).canTransferLeadershipTo(follower, now))
    }

    /** The log of a leader can also hold a change that makes the learner a voter, and that can still be replaced. */
    @Test
    fun `a learner cannot take over, however much of the log it has`() {
        assertFalse(report(committedVoters = setOf(leader)).canTransferLeadershipTo(follower, now))
    }

    private fun report(
        response: Long = now,
        match: Long = 9,
        commit: Long = 10,
        lastIndex: Long = 10,
        snapshotIndex: Long = 0,
        committedVoters: Set<ReplicaId> = setOf(leader, follower),
    ): RaftNodeReportImpl {
        val members = setOf(leader, follower)
        val committed = RaftGroupMembersState(0, members, committedVoters, leader)
        val group = RaftGroupMembersState(0, members, members, leader)
        val term = RaftTermState.restore(1, leader).withLeader(leader)
        val model = DefaultRaftModelFactory()
        val snapshot = model.createSnapshotEntryBuilder().setIndex(snapshotIndex).setTerm(1).build()
        val last = model.createLogEntryBuilder().setIndex(lastIndex).setTerm(1).build()
        val log = RaftLogStatsImpl(commit, last, snapshot, 0, 0, mapOf(follower to match))

        return RaftNodeReportImpl(API_CALL, "range", leader, group, committed, group, RaftRole.LEADER, RaftNodeStatus.ACTIVE,
            term, log, mapOf(follower to response), Optional.empty(), Optional.empty())
    }
}
