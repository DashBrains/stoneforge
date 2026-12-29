package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes

/** What should become of the members of a range. It stores no progress, so any node can go on with it at any time. */
internal sealed interface MembersPlan {
    /** The node that gets a copy, if there is one. */
    val newNode: String? get() = null

    /** Returns what the leader does next. */
    fun nextStep(range: LeaderView): MembersStep
}

/** The next step of a change to the members of one range. Each change of the members is one entry in the log of the range. */
internal sealed interface MembersStep {
    data class AddLearner(val nodeId: String) : MembersStep

    data class Promote(val nodeId: String) : MembersStep

    data class Remove(val nodeId: String) : MembersStep

    /** The same call can go on later. The new node does not have the data yet, or too few of the others answer. */
    data class Wait(val reason: String) : MembersStep

    /** The same call never works in this range. */
    data class Refused(val reason: String) : MembersStep

    /**
     * The plan needs no further changes in this range. The leader has applied every split
     * from before the last change of the members, and the range now holds the keys up to [end].
     */
    data class Done(val end: Bytes?) : MembersStep
}

/** What the leader of a range knows about its members. */
internal data class LeaderView(
    /** The committed members. */
    val members: Set<String>,
    val voters: Set<String>,
    /** How many voters a complete range has. */
    val voterCount: Int,
    /** The nodes that have about the whole log. */
    val caughtUp: Set<String>,
    /** The nodes that answered lately, the leader included. */
    val answering: Set<String>,
    /** The nodes that have applied every split of the range that the leader has applied, by their own reports. */
    val splitsApplied: Set<String>,
    /** Where the range ends after the last entry that the leader has applied, or `null` if it is the last one. */
    val end: Bytes?,
)
