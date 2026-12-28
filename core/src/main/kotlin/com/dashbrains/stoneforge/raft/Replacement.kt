package com.dashbrains.stoneforge.raft

/**
 * Replaces the node [old], which is lost, by the empty node [new]. It keeps no progress of its
 * own. The next step follows from the members of the range, so any node can go on at any time.
 *
 * The new node gets the data before anything else changes. The old node leaves before the new one
 * votes. With both among the voters, three of four would have to answer, and the loss of the new node
 * would stop the range for good.
 *
 * An unfinished [Move] can have left a voter too many. The range then has enough voters without the old node and needs no new one.
 *
 * Run only one replacement at a time. Two of them would remove each other's new node again and again.
 */
internal data class Replacement(val old: String, val new: String) : MembersPlan {

    init {
        require(old != new) { "a node cannot replace itself, because an empty node has forgotten how it voted" }
    }

    override fun nextStep(range: LeaderView): MembersStep {
        val otherLearner = (range.members - range.voters - new).firstOrNull()
        val hasEnough = (range.voters - old).size >= range.voterCount
        val isComplete = hasEnough && old !in range.voters

        return when {
            isComplete && old in range.members -> MembersStep.Remove(old)
            hasEnough && old in range.voters && new in range.members - range.voters -> MembersStep.Remove(new)
            hasEnough && old in range.voters -> removeOld(range.voters - old, range.answering)
            old in range.voters && new in range.voters -> MembersStep.Refused("both $old and $new already vote in this range")
            // The new node takes no place here. If it or another one learns, a move is adding it.
            isComplete && new !in range.voters -> MembersStep.Done(range.end)
            otherLearner != null -> MembersStep.Remove(otherLearner)
            isComplete -> MembersStep.Done(range.end)
            new !in range.members -> MembersStep.AddLearner(new)
            new !in range.caughtUp -> MembersStep.Wait("$new does not have the data yet")
            old in range.voters -> removeOld(range.voters - old, range.answering)
            else -> MembersStep.Promote(new)
        }
    }

    /** Without this check, a wrong ID would remove a healthy node and leave the range to one that is lost. */
    private fun removeOld(remaining: Set<String>, answering: Set<String>): MembersStep {
        val answeringCount = remaining.count { it in answering }

        return if (answeringCount > remaining.size / 2) MembersStep.Remove(old) else MembersStep.Wait("only $answeringCount of $remaining answer")
    }
}
