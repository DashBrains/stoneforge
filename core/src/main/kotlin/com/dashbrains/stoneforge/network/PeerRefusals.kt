package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.network.proto.SendResponse.Refusal
import java.net.InetSocketAddress

/**
 * Decides when this node has to stop because the others refuse it. That takes a majority of the voters that one of
 * them names, and at least two nodes. A single node could have met a wrong copy of this one first.
 *
 * A node that was removed or lost its data does not know who replaced whom since. So the refusals name the
 * voters, and the node also asks those that it did not know, see [judges].
 */
internal class PeerRefusals(private val onMajority: () -> Unit) {

    /** The voters that each refusing node named. */
    private val refusing = mutableMapOf<String, Map<String, InetSocketAddress?>>()
    private var hasMajority = false

    @Volatile
    private var named: Map<String, InetSocketAddress?> = emptyMap()

    /** Everyone who may decide about this node, as long as at least one node refuses it. */
    fun judges(): Map<String, InetSocketAddress?> = named

    /** A node that accepts a later message withdraws its refusal. */
    fun record(peerId: String, refusal: Refusal, voters: Map<String, InetSocketAddress?>) {
        val shouldStop = synchronized(this) {
            if (hasMajority) return

            when (refusal) {
                Refusal.REMOVED, Refusal.OTHER_INSTANCE -> refusing[peerId] = voters
                Refusal.NONE -> refusing.remove(peerId)
                else -> return
            }
            named = refusing.values.fold(emptyMap()) { all, some -> all + some }
            hasMajority = refusing.values.any { isMajority(it.keys) }
            hasMajority
        }

        if (shouldStop) onMajority()
    }

    private fun isMajority(voters: Set<String>): Boolean = voters.count { it in refusing } >= maxOf(2, voters.size / 2 + 1)
}
