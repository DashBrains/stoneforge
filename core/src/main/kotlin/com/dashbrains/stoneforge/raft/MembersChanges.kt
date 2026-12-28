package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.storage.KeyRange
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
    /** The range as of the last applied entry. */
    private val currentRange: () -> KeyRange,
    /** Returns the nodes that have reported the range with this end. */
    private val holdersUpToEndOf: (KeyRange) -> Set<String>,
) {

    /** The revision keeps a delayed request from interfering with a later change. */
    fun advance(plan: MembersPlan, membersIndex: Long): CompletableFuture<MembersStep> {
        val result = CompletableFuture<MembersStep>()

        node.report.whenComplete { ordered, failure ->
            val report = ordered?.result

            if (report == null || report.role != RaftRole.LEADER || report.committedMembers.logIndex != membersIndex) {
                result.completeExceptionally(StoreException.Unavailable(failure))
            } else {
                val view = viewOf(report)
                val step = plan.nextStep(view)
                if (step == MembersStep.Remove(config.nodeId)) {
                    val move = plan as? Move
                    val candidates = if (move == null) view.voters else view.voters intersect view.caughtUp
                    handOver(report, candidates, move?.to, result)
                } else {
                    take(step, report, result)
                }
            }
        }

        return result
    }

    /**
     * Lets another voter lead, so that this node can be removed. No other node ever gets its own removal into
     * its log. If this one restarted with it as a voter, it would count its own vote, which the others no longer
     * do, and could win an election without the newest writes. MicroRaft cannot restore it as a learner.
     */
    private fun handOver(report: RaftNodeReport, candidates: Set<String>, preferred: String?, result: CompletableFuture<MembersStep>) {
        val now = clock.millis()
        val ready = report.committedMembers.votingMembers.filter {
            it.nodeId in candidates && it != node.localEndpoint && report.canTransferLeadershipTo(it.asReplica, now)
        }
        val target = ready.firstOrNull { it.nodeId == preferred } ?: ready.firstOrNull()
            ?: return result.finish(MembersStep.Wait("no other voter can take over the range from ${config.nodeId}"))

        node.transferLeadership(target).whenComplete { _, failure ->
            if (failure == null) result.finish(MembersStep.Wait("${config.nodeId} led the range until now")) else result.completeExceptionally(StoreException.Unavailable(failure))
        }
    }

    private fun CompletableFuture<MembersStep>.finish(step: MembersStep) {
        complete(step)
    }

    /** MicroRaft refuses the change if the members are no longer those of the entry at [membersIndex]. */
    private fun take(step: MembersStep, report: RaftNodeReport, result: CompletableFuture<MembersStep>) {
        val members = report.committedMembers.toGroupMembers()
        val membersIndex = report.committedMembers.logIndex
        val (member, mode) = when (step) {
            // Every replica that the node had before was removed by a change up to that entry, so its number is lower.
            is MembersStep.AddLearner -> ReplicaId(step.nodeId, membersIndex + 1).takeIf { members.replicaOf(step.nodeId) == null } to MembershipChangeMode.ADD_LEARNER
            is MembersStep.Promote -> members.replicaOf(step.nodeId) to MembershipChangeMode.ADD_OR_PROMOTE_TO_FOLLOWER
            is MembersStep.Remove -> members.replicaOf(step.nodeId) to MembershipChangeMode.REMOVE_MEMBER
            is MembersStep.Wait, is MembersStep.Refused, is MembersStep.Done -> return result.finish(step)
        }

        if (member == null) return result.finish(MembersStep.Refused("the members do not allow the step $step"))

        local.changeMember(member, mode, membersIndex).whenComplete { _, failure ->
            if (failure == null) result.finish(step) else result.completeExceptionally(failure)
        }
    }

    private fun viewOf(report: RaftNodeReport): LeaderView {
        // The leader forgets what the others hold when it is elected, so 0 means that a node has not answered since.
        val matchIndexes = report.log.followerMatchIndices.filterValues { it > 0 }
        val oldestAnswer = clock.millis() - TimeUnit.SECONDS.toMillis(config.raft.leaderHeartbeatTimeoutSecs)
        val oldestEntry = report.log.commitIndex - config.raft.commitCountToTakeSnapshot / MISSING_ENTRY_DIVISOR

        val members = report.committedMembers.toGroupMembers()
        val range = currentRange()

        return LeaderView(
            members = members.nodeIds,
            voters = members.votingNodeIds,
            voterCount = config.voterCount,
            splitsApplied = holdersUpToEndOf(range) + config.nodeId,
            end = range.end,
            caughtUp = matchIndexes.filterValues { it >= oldestEntry }.keys.map { it.nodeId }.toSet() + config.nodeId,
            answering = report.heartbeatTimestamps.filter { (member, time) -> member in matchIndexes && time >= oldestAnswer }.keys
                .map { it.nodeId }.toSet() + config.nodeId,
        )
    }
}
