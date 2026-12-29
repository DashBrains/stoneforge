package com.dashbrains.stoneforge.raft

/**
 * Takes the copy of [node] away without a new one. That is only possible for a learner, or if the range has more voters than
 * it needs. A split in the middle of another change can leave both behind. If the node is not a member, there is nothing to do.
 */
internal data class Removal(
    val node: String,
    /** Whether nothing waits for the node anymore. The copy of a node that is only out of reach can then be missed for a while. */
    val isLost: Boolean,
) : MembersPlan {

    override fun nextStep(range: LeaderView): MembersStep = when {
        node !in range.members -> MembersStep.Done(range.end)
        node !in range.voters -> MembersStep.Remove(node)
        range.voters.size <= range.voterCount -> MembersStep.Refused("the range needs the copy of $node")
        else -> range.removeVoter(node, isLost)
    }
}

/** Removes a voter that the range does not need, once the others can go on without it. */
internal fun LeaderView.removeVoter(node: String, isLost: Boolean): MembersStep {
    // The upper range counts on every node that kept this one. A node that leaves before it has applied the split deletes
    // these keys as well, although its replica of the upper range has not got them.
    if (!isLost && node !in splitsApplied) return MembersStep.Wait("$node has not applied the last split")

    // A handover in a two-voter range needs both votes.
    if (!isLost && voters.size == 2 && node !in answering) return MembersStep.Wait("$node does not answer")

    val remaining = voters - node
    // The range has as many usable copies as it needs only with this one, until the other voter is back or lost.
    if (!isLost && remaining.count { it in answering } < voterCount) return MembersStep.Wait("a voter among $remaining does not answer")

    val ready = remaining.count { it in answering && it in caughtUp }

    return if (ready > remaining.size / 2) MembersStep.Remove(node)
    else MembersStep.Wait("only $ready of $remaining answer and have caught up")
}
