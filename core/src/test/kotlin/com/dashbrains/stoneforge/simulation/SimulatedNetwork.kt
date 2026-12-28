package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.network.NodeMessage
import com.dashbrains.stoneforge.network.NodeMessageCodec
import com.dashbrains.stoneforge.network.PeerMessageCodec
import com.dashbrains.stoneforge.raft.PeerStream
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeList
import java.util.concurrent.CompletableFuture

/** A real call gives up after the same time. */
private const val ASK_TIMEOUT_MILLIS = 15_000L

/**
 * Carries the messages between the nodes, and loses, delays and repeats some. Like a real connection, it notices at
 * once that a node is down, but not that a message was lost on the way. It also encodes the messages, because a
 * node stores log entries as the bytes that it received.
 */
internal class SimulatedNetwork(private val cluster: SimulatedCluster) {

    /** The chance of losing a message, and separately of delivering it twice or late. */
    var messageFaultRate = 0.0

    /** The chance that the stream of a message breaks soon after it, while both nodes keep running. */
    var streamFaultRate = 0.0
    var streamBreakCount = 0
        private set

    /** How much later than usual a message from one node to another arrives, or `null` if it gets lost. */
    var extraDelayMillis: (from: String, to: String) -> Long? = { _, _ -> 0 }

    /** Picks messages that get lost, by sender, receiver and range. */
    var dropMessage: (String, String, Long, ReplicaMessage) -> Boolean = { _, _, _, _ -> false }
    var dropNodeMessage: (String, String, NodeMessage) -> Boolean = { _, _, _ -> false }

    /** The ranges whose messages all get lost, as if they had no majority. */
    var silentRanges = emptySet<Long>()

    val traffic = RangeTraffic()
    val leaders = ObservedLeaders()

    /** By range of the applications, how often a node that was too far behind received the last part of another node's data. */
    val dataTransfers = mutableMapOf<Long, Int>()

    /** How many of the [dataTransfers] brought ranges along whose split the receiver had missed. */
    var missedSplitTransferCount = 0
        private set

    /** How often the list of nodes came as data to a node that was too far behind in its log. */
    var clusterTransferCount = 0
        private set

    private val loop = cluster.loop
    private val random = cluster.random
    private var isolated = emptySet<String>()

    /** Splits the network between [ids] and the other nodes until [heal]. */
    fun isolate(ids: Set<String>) {
        isolated = ids
    }

    fun heal() = isolate(emptySet())

    /** Brings a message to the replica of a range on another node. */
    fun send(sender: SimulatedNode, to: String, rangeId: Long, message: ReplicaMessage): PeerStream? {
        val raftMessage = (message as? ReplicaMessage.Raft)?.message
        if (raftMessage != null) leaders.observe(sender, to, rangeId, raftMessage, hasFetchedData = rangeId in dataTransfers)

        val receiver = reach(sender, to) ?: return null
        val stream = streamTo(sender, to) ?: return null
        breakAtTimes(sender, to, stream)
        traffic.sent(sender, to, rangeId, message)
        val extraDelay = extraDelayMillis(sender.id, to)
        if (extraDelay == null || rangeId in silentRanges || isUnlucky() || dropMessage(sender.id, to, rangeId, message)) return stream

        val encoded = PeerMessageCodec.encode(rangeId, message)
        val isRepeated = message !is ReplicaMessage.ChangeRequest && isUnlucky()
        repeat(if (isRepeated) 2 else 1) {
            loop.after(sender.diskDelayMillis + extraDelay + messageDelayMillis()) {
                if (!isConnected(sender.id, receiver)) return@after
                if (!receiver.membership.admits(sender.membership.identity)) return@after refuse(receiver, sender)

                if (!cluster.admitsEveryone) cluster.lists.requireMemory(sender.membership.identity, message)
                traffic.delivered(receiver, rangeId, message)
                receiver.replicas.receive(sender.id, rangeId, PeerMessageCodec.decode(sender.id, encoded), onHandled = {})
                if (message is ReplicaMessage.Data && message.part.nextKey == null) countTransfer(rangeId, message)
            }
        }

        return stream
    }

    /** Brings a message to another node as a whole. The receiver handles some of them before it refuses their sender. */
    fun send(sender: SimulatedNode, to: String, message: NodeMessage): PeerStream? {
        val receiver = reach(sender, to) ?: return null
        val stream = streamTo(sender, to) ?: return null
        breakAtTimes(sender, to, stream)
        val extraDelay = extraDelayMillis(sender.id, to)
        if (extraDelay == null || isUnlucky() || dropNodeMessage(sender.id, to, message)) {
            traffic.lost(message)
            return stream
        }

        val encoded = NodeMessageCodec.encode(message)
        repeat(if (isUnlucky()) 2 else 1) {
            loop.after(sender.diskDelayMillis + extraDelay + messageDelayMillis()) {
                if (!isConnected(sender.id, receiver)) return@after traffic.lost(message)

                val received = checkNotNull(NodeMessageCodec.decode(encoded)) { "$message became a message for a replica" }
                if (received is NodeMessage.Nodes) receiver.membership.learn(received.list)
                if (!receiver.membership.admits(sender.membership.identity)) return@after refuse(receiver, sender)
                if (received !is NodeMessage.Nodes) receiver.replicas.receive(sender.id, received, onHandled = {})
            }
        }

        return stream
    }

    /** The streams of [sender] to all nodes that it knows and that run. */
    fun streamsOf(sender: SimulatedNode): Map<String, PeerStream> {
        val streams = mutableMapOf<String, PeerStream>()
        for (id in sender.membership.directory.reachableNodes().keys) streamTo(sender, id)?.let { streams[id] = it }

        return streams
    }

    /** The nodes that answer [sender] and that it does not refuse. A real connection notices a cut after about 15 seconds, and this one at once. */
    fun reachableFrom(sender: SimulatedNode): Set<String> =
        (sender.membership.directory.reachableNodes().keys - sender.membership.directory.refusedNodes).filterTo(linkedSetOf()) { id -> reach(sender, id)?.let { isConnected(sender.id, it) } == true }

    /** A new stream starts with the list of the nodes. */
    private fun streamTo(sender: SimulatedNode, to: String): PeerStream? {
        if (reach(sender, to) == null) return null
        sender.outgoing[to]?.let { return it }

        val stream = PeerStream()
        sender.outgoing[to] = stream
        if (sender.membership.nodes.version > 0) send(sender, to, NodeMessage.Nodes(sender.membership.nodes))
        return stream
    }

    /** Asks the node [to] to store the record of [own], as the call of a joining or a moved node does. The way there and back can fail. */
    fun askToStore(from: SimulatedNode?, to: String, own: ClusterNode): CompletableFuture<NodeList> {
        val answer = CompletableFuture<NodeList>()
        loop.after(ASK_TIMEOUT_MILLIS) { answer.completeExceptionally(StoreException.Unavailable()) }

        loop.after(messageDelayMillis()) {
            val receiver = cluster.node(to)?.takeUnless { it.replicas.isStopping || (own.id in isolated) != (to in isolated) || isUnlucky() }
            val isKnown = from == null || from.membership.directory.reachableAddress(to) == cluster.addressOf(to)
            if (receiver == null || !isKnown) return@after

            receiver.membership.registry.join(own).whenComplete { list, failure ->
                loop.after(messageDelayMillis()) {
                    val hasArrived = receiver.alive && from?.alive != false && !isUnlucky()
                    if (hasArrived) if (failure == null) answer.complete(list) else answer.completeExceptionally(failure)
                }
            }
        }

        return answer
    }

    /** The refusal ends the stream and brings the list of the receiver, which can prove it. */
    private fun refuse(receiver: SimulatedNode, sender: SimulatedNode) {
        val list = receiver.membership.nodes
        loop.after(1 + random.nextLong(20)) {
            if (!sender.alive) return@after

            sender.membership.learn(list)
            sender.outgoing[receiver.id]?.let { breakStream(sender, receiver.id, it) }
        }
    }

    /** Returns the node if it runs and [sender] knows where. */
    private fun reach(sender: SimulatedNode, to: String): SimulatedNode? =
        cluster.node(to)?.takeIf { !it.membership.isExcluded && sender.membership.directory.reachableAddress(to) == cluster.addressOf(to) }

    private fun isConnected(from: String, receiver: SimulatedNode): Boolean = (from in isolated) == (receiver.id in isolated) && receiver.alive

    private fun breakAtTimes(sender: SimulatedNode, to: String, stream: PeerStream) {
        if (random.nextDouble() < streamFaultRate) loop.after(random.nextLong(30)) { breakStream(sender, to, stream) }
    }

    /** The messages on their way can still arrive, so the receiver may have a change whose sender saw the break. */
    private fun breakStream(sender: SimulatedNode, to: String, stream: PeerStream) {
        if (!sender.alive || !sender.outgoing.remove(to, stream)) return

        streamBreakCount++
        sender.replicas.connectionLost(stream)
    }

    private fun countTransfer(rangeId: Long, last: ReplicaMessage.Data) {
        if (rangeId == KeyRange.CLUSTER.id) {
            clusterTransferCount++
            return
        }

        dataTransfers.merge(rangeId, 1, Int::plus)
        if (last.part.rangeId != rangeId) missedSplitTransferCount++
    }

    /** An unlucky message arrives after the election timeout, when the cluster may have a new leader. */
    private fun messageDelayMillis(): Long = if (isUnlucky()) random.nextLong(3_000) else 1 + random.nextLong(20)

    private fun isUnlucky(): Boolean = random.nextDouble() < messageFaultRate
}
