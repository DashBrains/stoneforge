package com.dashbrains.stoneforge.raft

/**
 * Moves the copy of a healthy node to another one. The new node votes before the old one leaves, so there are never fewer
 * copies than before. It keeps no progress of its own. The next step follows from the members of the range.
 */
internal data class Move(val from: String, val to: String) : MembersPlan {
    init {
        require(from != to) { "the source and destination must differ" }
    }

    override fun nextStep(range: LeaderView): MembersStep {
        if (from !in range.members && to in range.voters) return MembersStep.Done(range.end)
        if (from !in range.voters) return MembersStep.Refused("$from does not vote in this range")
        if (to in range.voters) {
            if (range.voters.size <= range.voterCount) return MembersStep.Refused("both $from and $to already vote in this range")

            return removeSource(range)
        }
        // One voter too few means that a replacement is about to add its new node.
        if (range.voters.size != range.voterCount) return MembersStep.Refused("another change of voters is unfinished")

        // A replacement can be adding it. If each removed the new node of the other, neither would end.
        val otherLearner = (range.members - range.voters - to).firstOrNull()
        if (otherLearner != null) return MembersStep.Refused("$otherLearner is joining this range")
        if (to !in range.members) return MembersStep.AddLearner(to)
        if (to !in range.caughtUp) return MembersStep.Wait("$to does not have the data yet")

        val afterPromotion = range.voters + to
        val answering = afterPromotion.count { it in range.answering }
        val majority = afterPromotion.size / 2 + 1

        return if (answering >= majority) MembersStep.Promote(to)
        else MembersStep.Wait("only $answering of $afterPromotion answer, need $majority")
    }

    private fun removeSource(range: LeaderView): MembersStep {
        if (to !in range.caughtUp) return MembersStep.Wait("$to does not have the data yet")

        // The upper range counts on every node that kept this one. A node that leaves before it has applied the split deletes
        // these keys as well, although its replica of the upper range has not got them.
        if (from !in range.splitsApplied) return MembersStep.Wait("$from has not applied the last split")

        // A handover in a two-voter range needs both votes.
        if (range.voters.size == 2 && from !in range.answering) return MembersStep.Wait("$from does not answer")

        val remaining = range.voters - from
        val ready = remaining.count { it in range.answering && it in range.caughtUp }

        return if (ready > remaining.size / 2) MembersStep.Remove(from)
        else MembersStep.Wait("only $ready of $remaining answer and have caught up")
    }
}
