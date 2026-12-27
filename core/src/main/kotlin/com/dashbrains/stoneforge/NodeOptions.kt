package com.dashbrains.stoneforge

import com.dashbrains.stoneforge.network.joinCluster
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.NodeIdentity
import io.opentelemetry.api.OpenTelemetry
import java.net.InetSocketAddress
import java.nio.file.Path

/** The settings of one node. The nodes that create a cluster need the same [members], [splitKeys] and [autoSplit]. */
data class NodeOptions(
    val nodeId: String,
    /**
     * The address of every node that creates the cluster, this one included. Only the nodes themselves connect
     * to it. Keep the list after a node was replaced. The IDs cannot change, but the addresses can.
     *
     * A node with [joinThrough] needs only its own address here.
     */
    val members: Map<String, InetSocketAddress>,
    val dataDirectory: Path,
    /** How many log entries a range collects before it shortens its log. The node also keeps that many in memory. */
    val snapshotEntryCount: Int = 50_000,
    val openTelemetry: OpenTelemetry = OpenTelemetry.noop(),
    /**
     * Where a new range starts in a new cluster, in ascending order. Without any, one range holds all
     * keys. This setting cannot change once the cluster has been created. Use [KeyValueStore.split] to
     * cut ranges later. All keys of one write must lie in one range.
     */
    val splitKeys: List<Bytes> = emptyList(),
    /** Splits ranges that grow too large. Without it, only a caller splits a range. */
    val autoSplit: AutoSplit? = null,
    /**
     * The address of any running member, for a new node that takes the place of a dead one. The node asks it
     * for the members and the first split keys when it starts with an empty [dataDirectory], and not again
     * later. It holds no data until [StoneforgeNode.replaceNode] adds it to the cluster.
     */
    val joinThrough: InetSocketAddress? = null,
) {
    init {
        require(members.keys.none(String::isBlank)) { "a node ID cannot be blank" }
        require(nodeId in members) { "node $nodeId is not one of the members ${members.keys}" }
        require(snapshotEntryCount > 0) { "a snapshot needs at least one entry, got $snapshotEntryCount" }
        require(joinThrough == null || splitKeys.isEmpty()) { "a node that joins a cluster gets the first split keys from it" }
        KeyRange.requireValid(splitKeys)
    }

    /** Call this before anything else uses the [database]. */
    internal fun claimIdentity(database: NodeDatabase): NodeIdentity {
        val stored = NodeIdentity.read(database, nodeId)
        if (stored != null && !stored.isFounder) return stored
        check(stored == null || joinThrough == null) {
            "node $nodeId has already created a cluster with this data, so it cannot join another one. Use an empty data directory to join"
        }
        if (joinThrough == null) return NodeIdentity(nodeId, members.keys, splitKeys.toList(), founderAddresses = members).claim(database)

        val cluster = joinCluster(nodeId, joinThrough)
        return cluster.identity.claim(database, cluster.instances)
    }
}
