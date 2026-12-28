package com.dashbrains.stoneforge.raft

import io.microraft.RaftNodeStatus
import io.microraft.RaftRole
import io.microraft.report.RaftNodeReport

/** Followers answer a heartbeat every second. This allows for a late one, and is less than the election timeout. */
private const val MAX_ANSWER_AGE_MILLIS = 2_000L

/**
 * Under load, a healthy follower always misses the entries that are on their way to it. MicroRaft
 * sends it the rest during the transfer and gives up after about two seconds.
 */
private const val MAX_MISSING_ENTRIES = 1_000L

/**
 * Whether the leader that made this report can hand its range to [target]. Writes of the range wait
 * during a transfer, so a node that is down or far behind must not hold them up.
 */
internal fun RaftNodeReport.canTransferLeadershipTo(target: ReplicaId, now: Long): Boolean {
    if (role != RaftRole.LEADER || status != RaftNodeStatus.ACTIVE) return false
    if (target !in committedMembers.votingMembers) return false
    val lastAnswer = heartbeatTimestamps[target] ?: return false
    val matchIndex = log.followerMatchIndices[target] ?: return false

    // A new leader notes the time of its election as the last answer of every follower.
    val hasAnswered = matchIndex > 0
    // A follower behind the last snapshot can need data of the range that the log no longer holds.
    val canCatchUpFromLog = matchIndex >= log.lastSnapshotIndex

    return hasAnswered && canCatchUpFromLog && now - lastAnswer in 0..MAX_ANSWER_AGE_MILLIS && log.lastLogOrSnapshotIndex - matchIndex <= MAX_MISSING_ENTRIES
}
