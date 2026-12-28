package com.dashbrains.stoneforge.simulation

import io.microraft.model.message.AppendEntriesRequest
import io.microraft.model.message.RaftMessage
import io.microraft.model.message.TriggerLeaderElectionRequest
import io.microraft.model.message.VoteRequest

/** Finds out from the messages on the network who leads each range, and how leadership moves. */
internal class ObservedLeaders {

    /** By range, the node that sent log entries in the highest term so far, which only a leader does. */
    private val last = mutableMapOf<Long, Leader>()
    private val transferElections = mutableMapOf<Long, Leader>()

    /** Every request to take over a range, in order. */
    val requests = mutableListOf<LeadershipRequest>()

    var transferCount = 0
        private set

    operator fun get(rangeId: Long): Leader? = last[rangeId]

    /** [hasFetchedData] says whether some node had already fetched the data of the range. */
    fun observe(sender: SimulatedNode, to: String, rangeId: Long, message: RaftMessage, hasFetchedData: Boolean) {
        if (message is TriggerLeaderElectionRequest) {
            val isVoter = to in sender.replicas[rangeId].committedMembers.votingNodeIds
            requests += LeadershipRequest(rangeId, to, hasFetchedData, isVoter)
        }
        // Only a transfer starts a non-sticky election. Count it once its candidate becomes leader.
        if (message is VoteRequest && !message.isSticky) transferElections[rangeId] = Leader(sender.id, message.term)
        if (message is AppendEntriesRequest && message.term > (last[rangeId]?.term ?: 0)) {
            val leader = Leader(sender.id, message.term)
            last[rangeId] = leader
            if (transferElections.remove(rangeId) == leader) transferCount++
        }
    }

    data class Leader(val nodeId: String, val term: Int)
}

/** [hasFetchedData] says whether some node had already fetched the data of the range, and [isVoter] whether the target votes in it. */
internal class LeadershipRequest(val rangeId: Long, val target: String, val hasFetchedData: Boolean, val isVoter: Boolean)
