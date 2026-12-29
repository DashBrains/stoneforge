package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.NodeList
import com.dashbrains.stoneforge.storage.NodeRecords
import com.dashbrains.stoneforge.storage.NodeState
import java.util.concurrent.CompletableFuture

/** The cluster will never accept the node that asked to join. The message says why. */
internal class JoinRefused(message: String) : Exception(message)

/**
 * Changes the list of nodes in the cluster range. [read] has to be a strong read of the whole list.
 *
 * Each change reads the list, decides, and writes one record on the condition that nobody changed it meanwhile.
 * Then it reads again, so the list that a call returns contains the change. If the outcome of the write is
 * unknown, the call fails. The caller can repeat it, because the next one starts with what the list says then.
 */
internal class NodeRegistry(
    private val founders: Set<String>,
    private val copies: Int,
    private val read: () -> CompletableFuture<NodeList>,
    private val write: (Write) -> CompletableFuture<WriteResult>,
    /** Gets each list before the call that read it returns. */
    private val onRead: (NodeList) -> Unit,
) {
    /**
     * Stores the address of the node that calls this, and its record if it has none. The list that comes back can
     * also say that the node was removed or belongs to the cluster with another data directory.
     */
    fun register(node: ClusterNode): CompletableFuture<NodeList> = changeRecord { list ->
        val before = list[node.id]

        when {
            before == null -> node
            before.isUnregistered || !before.isRemoved && before.instanceId == node.instanceId -> node.copy(state = before.state).takeIf { it != before }
            else -> null
        }
    }

    /** Like [register], for a node that asks from outside. Fails with a [JoinRefused] if it cannot have this ID. */
    fun join(node: ClusterNode): CompletableFuture<NodeList> = changeRecord { list ->
        val before = list[node.id]
        val refusal = when {
            before == null && node.id in founders -> "node ${node.id} is one of the nodes that create the cluster, so use a new node ID"
            before == null -> null
            before.isRemoved -> "node ${node.id} was removed from the cluster, so use a new node ID"
            before.instanceId != node.instanceId -> "node ${node.id} belongs to the cluster with another data directory, so use a new node ID"
            else -> null
        }
        if (refusal != null) throw JoinRefused(refusal)

        if (before == null) node else before.copy(address = node.address).takeIf { it != before }
    }

    /** From now on, the ranges of the node move to others. A founder can leave before it was registered. */
    fun leave(nodeId: String): CompletableFuture<NodeList> = change { list ->
        val before = list[nodeId]
        require(before != null || nodeId in founders) { "node $nodeId is unknown to the cluster" }
        if (before != null && before.state != NodeState.ACTIVE) return@change null

        val remaining = list.nodes.values.asSequence()
            .filter { it.id != nodeId && it.state == NodeState.ACTIVE }
            .take(copies)
            .toList()
        require(remaining.size >= copies) {
            "removing $nodeId needs $copies other active nodes, so a new node must join first"
        }

        // Two concurrent removals must not count on one another's nodes.
        val leaving = (before ?: ClusterNode(nodeId, address = null, instanceId = 0)).copy(state = NodeState.LEAVING)
        NodeRecords.replace(before, leaving, keep = remaining)
    }

    /** A founder can be lost before it was registered. It gets a record as well, so that it cannot register later. */
    fun remove(nodeId: String): CompletableFuture<NodeList> = changeRecord { list ->
        val before = list[nodeId] ?: ClusterNode(nodeId, address = null, instanceId = 0)

        before.copy(state = NodeState.REMOVED).takeUnless { before.isRemoved }
    }

    /** [decide] returns the new record, or `null` if the list is right. */
    private fun changeRecord(decide: (NodeList) -> ClusterNode?): CompletableFuture<NodeList> =
        change { list -> decide(list)?.let { NodeRecords.replace(list[it.id], it) } }

    private fun change(decide: (NodeList) -> Write?): CompletableFuture<NodeList> {
        val result = CompletableFuture<NodeList>()
        attempt(decide, result)

        return result
    }

    /** Passes on each failure as it is, without the exception that dependent stages put around it. */
    private fun attempt(decide: (NodeList) -> Write?, result: CompletableFuture<NodeList>) {
        read().whenComplete { list, failure ->
            if (failure != null) return@whenComplete fail(result, failure)

            val change = try {
                onRead(list)
                decide(list)
            } catch (refusal: Exception) {
                return@whenComplete fail(result, refusal)
            }
            if (change == null) {
                result.complete(list)
                return@whenComplete
            }

            write(change).whenComplete { _, problem -> if (problem == null) attempt(decide, result) else fail(result, problem) }
        }
    }

    private fun fail(result: CompletableFuture<NodeList>, cause: Throwable) {
        result.completeExceptionally(cause)
    }
}
