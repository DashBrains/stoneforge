package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.network.NodeMessage
import com.dashbrains.stoneforge.network.PeerDirectory
import com.dashbrains.stoneforge.network.proto.SendResponse.Refusal
import com.dashbrains.stoneforge.raft.Replica
import com.dashbrains.stoneforge.range.LeavingNodes
import com.dashbrains.stoneforge.range.NodeRegistry
import com.dashbrains.stoneforge.range.NodeRemoval
import com.dashbrains.stoneforge.range.OwnRegistration
import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.KnownPeers
import com.dashbrains.stoneforge.storage.NodeIdentity
import com.dashbrains.stoneforge.storage.NodeList
import com.dashbrains.stoneforge.storage.StoredNodeList
import java.net.InetSocketAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

private const val SHARE_SECONDS = 1L

/** Longer than a node needs to stop once the list excludes it. */
private const val STOP_LIMIT_MILLIS = 5_000L

/** What a simulated node knows about the other nodes. It is wired like a real node, but for the network. */
internal class SimulatedMembership(
    private val cluster: SimulatedCluster,
    private val node: SimulatedNode,
    val identity: NodeIdentity,
    settings: Map<String, InetSocketAddress>,
) {
    private val stored = StoredNodeList(node.database, identity)
    val directory = PeerDirectory(identity, settings, stored, KnownPeers(node.database))
    val registry = NodeRegistry(
        identity.members,
        copies = identity.votersPerRange,
        read = { node.replicas.readNodes() },
        write = { node.replicas.writeNodes(it) },
        onRead = ::learn,
    )
    private val leaving = LeavingNodes(
        copies = identity.votersPerRange,
        leadingTerm = { node.replicas.cluster?.takeIf(Replica::isLeading)?.holding()?.term },
        nodes = stored::current,
        ranges = { node.replicas.locations.all },
        advance = { id, plan -> node.replicas.advance(id, plan) },
        remove = registry::remove,
        executor = node.executor,
    )
    val removal = NodeRemoval(
        ownId = node.id,
        copies = identity.votersPerRange,
        nodes = stored::current,
        reachable = { cluster.network.reachableFrom(node) },
        ranges = { node.replicas.locations.all },
        leave = registry::leave,
        isStopping = { !node.alive || node.replicas.isStopping },
        executor = node.executor,
        clock = cluster.loop.clock,
    )
    private val registration = OwnRegistration(
        own = ClusterNode(identity.nodeId, settings.getValue(identity.nodeId), identity.instanceId),
        nodes = stored::current,
        register = { if (cluster.isRegistrationPaused) CompletableFuture.failedFuture(StoreException.Unavailable()) else registry.register(it) },
        askNode = { id, own -> cluster.network.askToStore(node, id, own) },
        onNodeList = ::learn,
        executor = node.executor,
    )
    val nodes: NodeList get() = stored.current
    val isExcluded: Boolean get() = stored.exclusion != null && !cluster.admitsEveryone

    init {
        cluster.lists.onStart(identity, nodes)
    }

    /** Call this once the node has its replicas. */
    fun start() {
        stored.onChange = ::onChange
        if (isExcluded) node.replicas.stop()
        registration.start()
        node.replicas.stopped.thenRun(::close)
        leaving.start()
        shareFromNowOn()
    }

    fun close() {
        leaving.close()
        removal.close()
    }

    fun learn(list: NodeList) {
        stored.offer(list)
        cluster.lists.onLearned(identity, list, stored.current)
    }

    fun admits(sender: NodeIdentity): Boolean {
        if (cluster.admitsEveryone) return true
        if (directory.admit(sender.nodeId, sender.instanceId) != Refusal.NONE) return false

        cluster.lists.requireMember(identity, sender)
        return true
    }

    private fun onChange() {
        if (isExcluded) {
            node.replicas.stop()
            cluster.loop.after(STOP_LIMIT_MILLIS) { check(!node.alive || !node.isRunning) { "${node.id} goes on although the list excludes it" } }
        }
        node.executor.execute(::share)
    }

    /** A real stream loses nothing while it lasts. The simulated one does, so the node repeats its list. */
    private fun shareFromNowOn() {
        share()
        node.executor.schedule(::shareFromNowOn, SHARE_SECONDS, TimeUnit.SECONDS)
    }

    private fun share() {
        if (nodes.version == 0L || node.replicas.isStopping) return

        for (id in directory.reachableNodes().keys) cluster.network.send(node, id, NodeMessage.Nodes(nodes))
    }
}
