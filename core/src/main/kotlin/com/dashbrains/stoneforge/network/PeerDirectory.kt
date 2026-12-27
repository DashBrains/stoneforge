package com.dashbrains.stoneforge.network

import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Long enough to outlast a restart of the nodes that confirm an introduction. */
private const val INTRODUCTION_SECONDS = 60L

/**
 * Knows who belongs to the cluster and where to find them. The ranges of this node decide that. Two others
 * can be missing in its ranges.
 *
 * - A node that joins relies on the [contacts] that it got when it joined, until its own ranges contain it. The
 *   first part of a log can still name members that have been replaced since.
 * - A node that was away while another one was replaced does not know the new node. If the new one leads all
 *   ranges, nobody else could tell. The node therefore asks those it knows about each stranger, see
 *   [noteStranger] and [introduce].
 */
internal class PeerDirectory(
    private val nodeId: String,
    private val founders: Set<String>,
    private val settings: Map<String, InetSocketAddress>,
    private val contacts: Map<String, InetSocketAddress?>,
    private val members: () -> Map<String, InetSocketAddress?>,
    /** Nodes to ask whether this one still belongs to the cluster. This node does not listen to them. */
    private val judges: () -> Map<String, InetSocketAddress?>,
    private val nanoTime: () -> Long,
) {
    private val isFounder = nodeId in founders
    private val strangers = ConcurrentHashMap.newKeySet<String>()
    private val introduced = ConcurrentHashMap<String, Introduction>()

    /** The members of the ranges of this node. */
    fun currentMembers(): Map<String, InetSocketAddress?> = members().let { current -> current.mapValues { (id, _) -> addressOf(id, current) } }

    fun membersForTraffic(): Set<String> = idsForTraffic(members())

    /** Everyone to connect to. */
    fun reachableNodes(): Map<String, InetSocketAddress?> {
        val current = members()
        val now = nanoTime()
        introduced.entries.removeIf { (id, introduction) -> id in current || now - introduction.confirmedAt > TimeUnit.SECONDS.toNanos(INTRODUCTION_SECONDS) }

        return judges() + idsForTraffic(current).associateWith { addressOf(it, current) }
    }

    fun reachableAddress(id: String): InetSocketAddress? {
        val current = members()

        return if (id in idsForTraffic(current)) addressOf(id, current) else null
    }

    /**
     * Remembers a sender that this node does not take for a member. A founder was in the ranges from the start
     * and never comes back under its ID, so the ranges are right about it.
     */
    fun noteStranger(id: String) {
        if (id !in founders) strangers += id
    }

    /** Returns the strangers since the last call. */
    fun takeStrangers(): Set<String> = strangers.toSet().also(strangers::removeAll)

    /** Those that this node accepts only because others know them. They need to be confirmed from time to time. */
    fun introducedNodes(): Set<String> = introduced.keys.toSet()

    /** Accepts those of the [asked] strangers that another node [described] as members, until a range of this node has them. */
    fun introduce(asked: Set<String>, described: Map<String, InetSocketAddress?>) {
        val now = nanoTime()
        for ((id, address) in described) if (id in asked && address != null) introduced[id] = Introduction(address, now)
    }

    private fun idsForTraffic(current: Map<String, InetSocketAddress?>): Set<String> {
        val known = if (isFounder || nodeId in current) current.keys else contacts.keys

        return if (introduced.isEmpty()) known else known + introduced.keys
    }

    private fun addressOf(id: String, current: Map<String, InetSocketAddress?>): InetSocketAddress? =
        settings[id] ?: current[id] ?: introduced[id]?.address ?: contacts[id]

    private class Introduction(val address: InetSocketAddress, val confirmedAt: Long)
}
