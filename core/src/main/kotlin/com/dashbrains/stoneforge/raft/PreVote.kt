package com.dashbrains.stoneforge.raft

import io.microraft.model.impl.DefaultRaftModelFactory
import io.microraft.model.message.PreVoteResponse

private val models = DefaultRaftModelFactory()

/**
 * Turns a refusal from a node in a later term into a consent, so that this node, which is in
 * [ownTerm], starts a real election. It loses that one, but MicroRaft then takes over the later term.
 *
 * MicroRaft ignores the later term in the refusal itself. If this node has the longer log, the two
 * nodes would then refuse each other forever, one for the term and the other for the log.
 *
 * This cannot give a term two leaders, because a pre-vote is no vote. A real election in a term that
 * is already over does not disturb a leader either.
 */
internal fun PreVoteResponse.orConsentToLearnTerm(ownTerm: Int): PreVoteResponse {
    // The other node refuses for the term only if its own is above the next one of this node.
    if (isGranted || term <= ownTerm + 1) return this

    return models.createPreVoteResponseBuilder().setGroupId(groupId).setSender(sender).setTerm(term).setGranted(true).build()
}
