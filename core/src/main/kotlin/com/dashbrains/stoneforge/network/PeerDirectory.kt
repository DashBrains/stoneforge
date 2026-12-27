package com.dashbrains.stoneforge.network

import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap

/**
 * Knows who belongs to the cluster and where to find them. The ranges of this node decide that. Two others
 * can be missing in its ranges.
 *
 * - A node that joins has no data yet, so it relies on the [contacts] that it got when it joined.
 * - A node that was away while another one was replaced does not know the new node. If the new one leads all
 *   ranges, nobody else could tell. The node therefore asks those it knows about each stranger, see
 *   [noteStranger] and [introduce].
 */
internal class PeerDirectory(
    private val settings: Map<String, InetSocketAddress>,
    private val contacts: Map<String, InetSocketAddress?>,
    private val members: () -> Map<String, InetSocketAddress?>,
    private val useContacts: () -> Boolean,
) {
    private val strangers = ConcurrentHashMap.newKeySet<String>()
    private val introduced = ConcurrentHashMap<String, InetSocketAddress>()

    /** The members of the ranges of this node. */
    fun currentMembers(): Map<String, InetSocketAddress?> = members().let { current -> current.mapValues { (id, _) -> addressOf(id, current) } }

    fun membersForTraffic(): Set<String> = idsForTraffic(members())

    fun reachableMembers(): Map<String, InetSocketAddress?> {
        val current = members()
        introduced.keys.removeAll(current.keys)

        return idsForTraffic(current).associateWith { addressOf(it, current) }
    }

    fun reachableAddress(id: String): InetSocketAddress? {
        val current = members()

        return if (id in idsForTraffic(current)) addressOf(id, current) else null
    }

    /** Remembers a sender that this node does not take for a member. */
    fun noteStranger(id: String) {
        strangers += id
    }

    /** Returns the strangers since the last call. */
    fun takeStrangers(): Set<String> = strangers.toSet().also(strangers::removeAll)

    /** Accepts those of the [asked] strangers that another node [described] as members, until a range of this node has them. */
    fun introduce(asked: Set<String>, described: Map<String, InetSocketAddress?>) {
        for ((id, address) in described) if (id in asked && address != null) introduced[id] = address
    }

    private fun idsForTraffic(current: Map<String, InetSocketAddress?>): Set<String> {
        val known = if (useContacts()) contacts.keys else current.keys

        return if (introduced.isEmpty()) known else known + introduced.keys
    }

    private fun addressOf(id: String, current: Map<String, InetSocketAddress?>): InetSocketAddress? =
        settings[id] ?: current[id] ?: introduced[id] ?: contacts[id]
}
