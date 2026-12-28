package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.network.proto.SendResponse.Refusal
import com.dashbrains.stoneforge.storage.KnownPeers
import com.dashbrains.stoneforge.storage.NodeIdentity
import com.dashbrains.stoneforge.storage.NodeList
import com.dashbrains.stoneforge.storage.StoredNodeList
import org.slf4j.LoggerFactory
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap

private val logger = LoggerFactory.getLogger(PeerDirectory::class.java)

/**
 * Knows who belongs to the cluster and where to find them. The list of nodes decides that.
 *
 * A founder that has no record yet belongs to the cluster as well. Otherwise the founders could not elect
 * the first leader, without whom none of them can register.
 */
internal class PeerDirectory(
    private val identity: NodeIdentity,
    private val settings: Map<String, InetSocketAddress>,
    private val nodes: StoredNodeList,
    private val knownPeers: KnownPeers,
) {
    /** The instances that this node refused without a proof. Each is logged once. */
    private val doubted = ConcurrentHashMap.newKeySet<Long>()

    private val refused = ConcurrentHashMap.newKeySet<String>()

    /**
     * The nodes that have lost their data, as far as this node can tell. Each sent its last message from another instance than the known one.
     * They can still accept messages, but nobody takes theirs.
     */
    val refusedNodes: Set<String> get() = refused

    /** Everyone who belongs to the cluster, this node included. */
    fun members(): Set<String> = nodes.current.let { it.activeIds + unregisteredFounders(it) }

    /** Everyone to connect to. An address is missing only if this node was never told one. */
    fun reachableNodes(): Map<String, InetSocketAddress?> = (members() - identity.nodeId).associateWith(::addressOf)

    fun reachableAddress(id: String): InetSocketAddress? {
        val list = nodes.current
        val belongs = list[id]?.isRemoved?.not() ?: (id in identity.members)

        return if (belongs) addressOf(id) else null
    }

    /** Where the founders are, for a node that joins. */
    fun founderAddresses(): Map<String, InetSocketAddress?> = identity.members.associateWith(::addressOf)

    /** The instances of the founders without a record in [list], as far as this node knows them, for a node that joins. */
    fun metFounders(list: NodeList): Map<String, Long> = unregisteredFounders(list)
        .mapNotNull { id -> (if (id == identity.nodeId) identity.instanceId else knownPeers[id])?.let { id to it } }.toMap()

    /**
     * Decides whether this node takes messages from [instanceId] of [sender]. It remembers the first instance
     * of a founder that has no record yet before it answers.
     */
    fun admit(sender: String, instanceId: Long): Refusal {
        val record = nodes.current[sender]
        val isUnregistered = record == null || record.isUnregistered
        val firstMet = if (isUnregistered && sender in identity.members) knownPeers.remember(sender, instanceId) else null
        val standing = peerStanding(instanceId, record, firstMet)
        if (standing == Refusal.OTHER_INSTANCE) refused += sender else refused -= sender

        if (standing == Refusal.OTHER_INSTANCE && isUnregistered && doubted.add(instanceId)) {
            logger.error(
                "node {} refuses {}, which came back with another data directory before it was registered. It has lost its data, so replace it by a new node",
                identity.nodeId, sender,
            )
        }

        return standing
    }

    private fun unregisteredFounders(list: NodeList): List<String> = identity.members.filter { id -> list[id].let { it == null || it.isUnregistered } }

    private fun addressOf(id: String): InetSocketAddress? = settings[id] ?: nodes.current[id]?.address ?: identity.founderAddresses[id]
}
