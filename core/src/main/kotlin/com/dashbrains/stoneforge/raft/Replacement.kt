package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.storage.GroupMembers

/** What has to happen next in one range to replace a node. Each change of the members is one entry in the log of the range. */
internal sealed interface ReplacementStep {
    data class AddLearner(val nodeId: String) : ReplacementStep

    data class Promote(val nodeId: String) : ReplacementStep

    data class Remove(val nodeId: String) : ReplacementStep

    /** The same call can go on later. The new node does not have the data yet, or too few of the others answer. */
    data class Wait(val reason: String) : ReplacementStep

    /** The same call never works in this range. */
    data class Refused(val reason: String) : ReplacementStep

    /**
     * The range is complete without the old node. It may never have had that node. The leader has applied every split
     * from before the last change of the members, and the range now holds the keys up to [end]. The range behind that key
     * can still have the old node, so somebody has to look at it as well.
     */
    data class Done(val end: Bytes?) : ReplacementStep
}

/** What the leader of a range knows about its members. */
internal data class LeaderView(
    /** The committed members. */
    val members: GroupMembers,
    /** Who kept the range before the first entry of its log. */
    val firstMembers: GroupMembers,
    /** How many voters a complete range has. */
    val voterCount: Int,
    /** The nodes that have about the whole log. */
    val caughtUp: Set<String>,
    /** The nodes that answered lately, the leader included. */
    val answering: Set<String>,
    /** Where the range ends after the last entry that the leader has applied, or `null` if it is the last one. */
    val end: Bytes?,
)

/**
 * Replaces the node [old], which is lost, by the empty node [new]. It keeps no progress of its
 * own. The next step follows from the members of the range, so any node can go on at any time.
 *
 * The new node gets the data before anything else changes. The old node leaves before the new one
 * votes. With both among the voters, three of four would have to answer, and the loss of the new node
 * would stop the range for good.
 *
 * Run only one replacement at a time. Two of them would remove each other's new node again and again.
 */
internal data class Replacement(val old: String, val new: String) {

    init {
        require(old != new) { "a node cannot replace itself, because an empty node has forgotten how it voted" }
    }

    /** Returns the next step for one range. */
    fun nextStep(range: LeaderView): ReplacementStep {
        val members = range.members
        val otherLearner = (members.all - members.voting - new).firstOrNull()
        val isComplete = old !in members.voting && members.voting.size >= range.voterCount

        return when {
            old in members.voting && new in members.voting -> ReplacementStep.Refused("both $old and $new already vote in this range")
            isComplete && old in members.all -> ReplacementStep.Remove(old)
            // The new node takes no place here, so whoever else learns does not disturb it.
            isComplete && new !in members.voting -> ReplacementStep.Done(range.end)
            otherLearner != null -> ReplacementStep.Remove(otherLearner)
            isComplete -> ReplacementStep.Done(range.end)
            new !in members.all && new in range.firstMembers.all -> ReplacementStep.Refused("$new kept this range before, so the new node needs another ID")
            new !in members.all -> ReplacementStep.AddLearner(new)
            new !in range.caughtUp -> ReplacementStep.Wait("$new does not have the data yet")
            old in members.voting -> removeOld(members.voting - old, range.answering)
            else -> ReplacementStep.Promote(new)
        }
    }

    /** Without this check, a wrong ID would remove a healthy node and leave the range to one that is lost. */
    private fun removeOld(remaining: Set<String>, answering: Set<String>): ReplacementStep {
        val answeringCount = remaining.count { it in answering }

        return if (answeringCount > remaining.size / 2) ReplacementStep.Remove(old) else ReplacementStep.Wait("only $answeringCount of $remaining answer")
    }
}
