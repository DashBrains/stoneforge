package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.KeyRange
import java.net.InetSocketAddress
import java.util.concurrent.CompletableFuture

internal interface ReplacementRange {
    val range: KeyRange

    fun advance(replacement: Replacement): CompletableFuture<ReplacementStep>

    fun catchUp(): CompletableFuture<Unit>
}

/** What has to happen next in one range to replace a node. Each change of the members is one entry in the log of the range. */
internal sealed interface ReplacementStep {
    data class AddLearner(val nodeId: String, val address: InetSocketAddress) : ReplacementStep

    data class Promote(val nodeId: String) : ReplacementStep

    data class Remove(val nodeId: String) : ReplacementStep

    /** The same call can go on later. The new node does not have the data yet, or too few of the others answer. */
    data class Wait(val reason: String) : ReplacementStep

    /** The same call never works in this range. */
    data class Refused(val reason: String) : ReplacementStep

    data object Done : ReplacementStep

    /** The range is complete without either of the two. An earlier replacement gave it to another node, which can be dead by now. */
    data class NotReplaced(val voters: Set<String>) : ReplacementStep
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
)

/**
 * Replaces the node [old], which is lost, by the empty node [new] at [address]. It keeps no progress of its
 * own. The next step follows from the members of the range, so any node can go on at any time.
 *
 * The new node gets the data before anything else changes. The old node leaves before the new one
 * votes. With both among the voters, three of four would have to answer, and the loss of the new node
 * would stop the range for good.
 *
 * Run only one replacement at a time. Two of them would remove each other's new node again and again.
 */
internal data class Replacement(val old: String, val new: String, val address: InetSocketAddress) {

    init {
        require(old != new) { "a node cannot replace itself, because an empty node has forgotten how it voted" }
    }

    /** Returns the next step for one range. */
    fun nextStep(range: LeaderView): ReplacementStep {
        val members = range.members
        val otherLearner = (members.all - members.voting - new).firstOrNull()
        val isComplete = old !in members.voting && members.voting.size >= range.voterCount
        val otherAddress = members.addresses[new]?.takeUnless { it.hostString == address.hostString && it.port == address.port }

        return when {
            old in members.voting && new in members.voting -> ReplacementStep.Refused("both $old and $new already vote in this range")
            isComplete && new !in members.voting -> ReplacementStep.NotReplaced(members.voting)
            otherLearner != null -> ReplacementStep.Remove(otherLearner)
            otherAddress != null && new in members.voting ->
                ReplacementStep.Refused("$new already votes in this range at ${otherAddress.hostString}:${otherAddress.port}, and its address cannot change")
            // It comes back with the right address in the next step. It has never voted, so nothing is lost.
            otherAddress != null -> ReplacementStep.Remove(new)
            isComplete -> ReplacementStep.Done
            new !in members.all && new in range.firstMembers.all -> ReplacementStep.Refused("$new kept this range before, so the new node needs another ID")
            new !in members.all -> ReplacementStep.AddLearner(new, address)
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
