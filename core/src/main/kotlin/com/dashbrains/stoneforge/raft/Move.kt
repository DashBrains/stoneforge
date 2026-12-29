package com.dashbrains.stoneforge.raft

/**
 * Moves the copy of a healthy node to another one. The new node votes before the old one leaves, so there are never fewer
 * copies than before. It keeps no progress of its own. The next step follows from the members of the range.
 */
internal data class Move(val from: String, val to: String) : MembersPlan {
    init {
        require(from != to) { "the source and destination must differ" }
    }

    override val newNode: String get() = to

    override fun nextStep(range: LeaderView): MembersStep {
        if (from !in range.members && to in range.voters) return MembersStep.Done(range.end)
        if (from !in range.voters) return MembersStep.Refused("$from does not vote in this range")
        if (to in range.voters) {
            if (range.voters.size <= range.voterCount) return MembersStep.Refused("both $from and $to already vote in this range")

            return if (to in range.caughtUp) range.removeVoter(from, isLost = false) else MembersStep.Wait("$to does not have the data yet")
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
}
