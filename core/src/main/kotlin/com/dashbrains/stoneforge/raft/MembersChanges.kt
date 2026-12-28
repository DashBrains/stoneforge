package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.StoreException
import io.microraft.MembershipChangeMode
import io.microraft.RaftNode
import io.microraft.RaftRole
import io.microraft.report.RaftNodeReport
import java.time.Clock
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Under load, the new node always misses some entries. It may miss one in so many of those between two snapshots. */
private const val MISSING_ENTRY_DIVISOR = 10

/** Changes the members of one range while this node leads it. */
internal class MembersChanges(
    private val node: RaftNode,
    private val local: LocalRaft,
    private val config: ReplicaConfig,
    private val clock: Clock,
    /** Where the range ends after the last applied entry. */
    private val currentEnd: () -> Bytes?,
) {

    /** The revision also keeps a delayed request from interfering with a later replacement. */
    fun advance(replacement: Replacement, membersIndex: Long): CompletableFuture<ReplacementStep> {
        val result = CompletableFuture<ReplacementStep>()

        node.report.whenComplete { ordered, failure ->
            val report = ordered?.result

            if (report == null || report.role != RaftRole.LEADER || report.committedMembers.logIndex != membersIndex) {
                result.completeExceptionally(StoreException.Unavailable(failure))
            } else {
                val step = replacement.nextStep(viewOf(report))
                if (step == ReplacementStep.Remove(config.nodeId)) handOver(report, result) else take(step, report.committedMembers.logIndex, result)
            }
        }

        return result
    }

    /**
     * Lets another voter lead, so that this node can be removed. No other node ever gets its own removal into
     * its log. If this one restarted with it as a voter, it would count its own vote, which the others no longer
     * do, and could win an election without the newest writes. MicroRaft cannot restore it as a learner.
     */
    private fun handOver(report: RaftNodeReport, result: CompletableFuture<ReplacementStep>) {
        val target = report.committedMembers.votingMembers.firstOrNull { report.canTransferLeadershipTo(it as NodeId, clock.millis()) }
            ?: return result.finish(ReplacementStep.Wait("no other voter can take over the range from ${config.nodeId}"))

        node.transferLeadership(target).whenComplete { _, failure ->
            if (failure == null) result.finish(ReplacementStep.Wait("${config.nodeId} led the range until now")) else result.completeExceptionally(StoreException.Unavailable(failure))
        }
    }

    private fun CompletableFuture<ReplacementStep>.finish(step: ReplacementStep) {
        complete(step)
    }

    /** MicroRaft refuses the change if the members are no longer those of the entry at [membersIndex]. */
    private fun take(step: ReplacementStep, membersIndex: Long, result: CompletableFuture<ReplacementStep>) {
        val (member, mode) = when (step) {
            is ReplacementStep.AddLearner -> NodeId(step.nodeId) to MembershipChangeMode.ADD_LEARNER
            is ReplacementStep.Promote -> NodeId(step.nodeId) to MembershipChangeMode.ADD_OR_PROMOTE_TO_FOLLOWER
            is ReplacementStep.Remove -> NodeId(step.nodeId) to MembershipChangeMode.REMOVE_MEMBER
            is ReplacementStep.Wait, is ReplacementStep.Refused, is ReplacementStep.Done -> return result.finish(step)
        }

        local.changeMember(member, mode, membersIndex).whenComplete { _, failure ->
            if (failure == null) result.finish(step) else result.completeExceptionally(failure)
        }
    }

    private fun viewOf(report: RaftNodeReport): LeaderView {
        // The leader forgets what the others hold when it is elected, so 0 means that a node has not answered since.
        val matchIndexes = report.log.followerMatchIndices.filterValues { it > 0 }
        val oldestAnswer = clock.millis() - TimeUnit.SECONDS.toMillis(config.raft.leaderHeartbeatTimeoutSecs)
        val oldestEntry = report.log.commitIndex - config.raft.commitCountToTakeSnapshot / MISSING_ENTRY_DIVISOR

        return LeaderView(
            members = report.committedMembers.toGroupMembers(),
            firstMembers = report.initialMembers.toGroupMembers(),
            voterCount = config.voterCount,
            end = currentEnd(),
            caughtUp = matchIndexes.filterValues { it >= oldestEntry }.keys.map { it.nodeId }.toSet(),
            answering = report.heartbeatTimestamps.filter { (member, time) -> member in matchIndexes && time >= oldestAnswer }.keys
                .map { it.nodeId }.toSet() + config.nodeId,
        )
    }
}
