package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.network.proto.SendResponse.Refusal

/** Counts refusals from distinct voters and withdraws each vote when that peer accepts a later message. */
internal class PeerRefusals(private val voters: () -> Set<String>, private val onMajority: () -> Unit) {
    private val refusing = mutableSetOf<String>()
    private var reachedMajority = false

    fun record(peerId: String, refusal: Refusal) {
        val shouldStop = synchronized(this) {
            if (reachedMajority) return

            when (refusal) {
                Refusal.REMOVED, Refusal.OTHER_INSTANCE -> refusing.add(peerId)
                Refusal.NONE -> refusing.remove(peerId)
                else -> return
            }

            val knownVoters = voters()
            val threshold = maxOf(2, knownVoters.size / 2 + 1)
            reachedMajority = knownVoters.count { it in refusing } >= threshold
            reachedMajority
        }

        if (shouldStop) onMajority()
    }
}
