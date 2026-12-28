package com.dashbrains.stoneforge

import com.dashbrains.stoneforge.network.JoinAnswer
import com.dashbrains.stoneforge.network.joinCluster
import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.DEFAULT_COPIES
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.NodeIdentity
import com.dashbrains.stoneforge.storage.requireValidCopies
import com.dashbrains.stoneforge.storage.unresolved
import io.opentelemetry.api.OpenTelemetry
import java.net.InetSocketAddress
import java.nio.file.Path
import java.time.Duration

private val SHORTEST_TIME_UNTIL_LOST = Duration.ofMinutes(1)

/** The settings of one node. The nodes that create a cluster need the same [members], [splitKeys], [copies] and [autoSplit]. */
data class NodeOptions(
    val nodeId: String,
    /**
     * The address of every node that creates the cluster, this one included. Only the nodes themselves connect
     * to it. Keep the list after a node was replaced. The IDs cannot change, but the addresses can.
     *
     * A node with [joinThrough] needs only its own address here. If that has changed at the next start, the node
     * tells the cluster.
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
     * The address of any running member, for a new node. The member adds the node to the list of nodes when the
     * node starts with an empty [dataDirectory], and is not asked again later. That needs a majority of the
     * nodes that keep the list. The cluster then moves some ranges to the node until each node has about the same amount of data. The
     * node accepts every call from the start and passes on those for other ranges. It takes [splitKeys] and [copies] from the cluster.
     */
    val joinThrough: InetSocketAddress? = null,
    /**
     * How many nodes keep each range. The number must be odd, and it cannot change once the cluster has been created.
     * A cluster with more [members] spreads the ranges over them. With fewer, each node keeps everything.
     */
    val copies: Int = DEFAULT_COPIES,
    /**
     * How long a node can be out of reach before the cluster gives its ranges to other nodes. The node does not lose its place in the
     * cluster. If it comes back, it gets data again. A restart or an upgrade should take less than this, because every range of the
     * node is copied. The setting of the node that leads the list of nodes counts, so give all nodes the same one.
     */
    val replaceLostNodesAfter: Duration = Duration.ofMinutes(30),
) {
    init {
        require(members.keys.none(String::isBlank)) { "a node ID cannot be blank" }
        require(nodeId in members) { "node $nodeId is not one of the members ${members.keys}" }
        require(snapshotEntryCount > 0) { "a snapshot needs at least one entry, got $snapshotEntryCount" }
        requireValidCopies(copies)
        require(replaceLostNodesAfter >= SHORTEST_TIME_UNTIL_LOST) { "a node can be lost after one minute at the earliest, got $replaceLostNodesAfter" }
        require(joinThrough == null || splitKeys.isEmpty()) { "a node that joins a cluster gets the first split keys from it" }
        require(joinThrough == null || copies == DEFAULT_COPIES) { "a node that joins a cluster gets the number of copies from it" }
        KeyRange.requireValid(splitKeys)
    }

    /** Call this before anything else uses the [database]. A new node calls [join] with its own record and [joinThrough]. */
    internal fun claimIdentity(database: NodeDatabase, join: (ClusterNode, InetSocketAddress) -> JoinAnswer = ::joinCluster): NodeIdentity {
        val stored = NodeIdentity.read(database, nodeId)
        if (stored != null && !stored.isFounder) return stored
        check(stored == null || joinThrough == null) {
            "node $nodeId has already created a cluster with this data, so it cannot join another one. Use an empty data directory to join"
        }
        if (joinThrough == null) {
            check(!NodeIdentity.isJoining(database, nodeId)) {
                "node $nodeId began to join a cluster with this data, so it needs the address of a running member to go on"
            }
            return NodeIdentity(nodeId, members.keys, splitKeys.toList(), founderAddresses = members, copies = copies).claim(database)
        }

        // On the disk before the cluster hears of it, or a crash could leave a registered node that no disk has.
        val instanceId = NodeIdentity.prepareToJoin(database, nodeId)
        val own = ClusterNode(nodeId, members.getValue(nodeId).unresolved(), instanceId)
        val cluster = join(own, joinThrough)

        return cluster.identityOf(own).claim(database, cluster.nodes, cluster.metFounders)
    }
}
