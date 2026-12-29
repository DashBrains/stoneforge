package com.dashbrains.stoneforge.raft

/**
 * Replaces the node [old], which is lost, by the empty node [new]. If [old] is `null`, the range has only a voter too few, because
 * an earlier replacement stopped after it had removed the old node. It keeps no progress of its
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
internal data class Replacement(val old: String?, val new: String) : MembersPlan {

    init {
        require(old != new) { "a node cannot replace itself, because an empty node has forgotten how it voted" }
    }

    override val newNode: String get() = new

    override fun nextStep(range: LeaderView): MembersStep {
        val otherLearner = (range.members - range.voters - new).firstOrNull()
        val remaining = range.voters.filterTo(mutableSetOf()) { it != old }
        val hasEnough = remaining.size >= range.voterCount
        val isComplete = hasEnough && old !in range.voters

        return when {
            isComplete && old != null && old in range.members -> MembersStep.Remove(old)
            hasEnough && old != null && old in range.voters && new in range.members - range.voters -> MembersStep.Remove(new)
            hasEnough && old != null && old in range.voters -> removeOld(old, remaining, range.answering)
            old in range.voters && new in range.voters -> MembersStep.Refused("both $old and $new already vote in this range")
            // The new node takes no place here. If it or another one learns, a move is adding it.
            isComplete && new !in range.voters -> MembersStep.Done(range.end)
            otherLearner != null -> MembersStep.Remove(otherLearner)
            isComplete -> MembersStep.Done(range.end)
            new !in range.members -> MembersStep.AddLearner(new)
            new !in range.caughtUp -> MembersStep.Wait("$new does not have the data yet")
            old != null && old in range.voters -> removeOld(old, remaining, range.answering)
            else -> MembersStep.Promote(new)
        }
    }

    /** Without this check, a wrong ID would remove a healthy node and leave the range to one that is lost. */
    private fun removeOld(old: String, remaining: Set<String>, answering: Set<String>): MembersStep {
        val answeringCount = remaining.count { it in answering }

        return if (answeringCount > remaining.size / 2) MembersStep.Remove(old) else MembersStep.Wait("only $answeringCount of $remaining answer")
    }
}
