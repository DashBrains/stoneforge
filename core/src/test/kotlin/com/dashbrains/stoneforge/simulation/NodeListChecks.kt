package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.NodeIdentity
import com.dashbrains.stoneforge.storage.NodeList
import com.dashbrains.stoneforge.storage.NodeState
import io.microraft.model.message.AppendEntriesSuccessResponse
import io.microraft.model.message.PreVoteResponse
import io.microraft.model.message.VoteResponse

/**
 * Checks what the nodes do with the list of nodes. It keeps its own record of what each node was told, also
 * across power losses, so it does not rely on what the nodes remember.
 */
internal class NodeListChecks {

    /** Lists with the same version have to be equal, wherever they come from. */
    private val contents = mutableMapOf<Long, Map<String, ClusterNode>>()

    /** By the instance of a node, the newest list that it was told. */
    private val newest = mutableMapOf<Long, NodeList>()

    /** The data directory that each ID started with. Any other one lacks the votes of the node. */
    private val firstInstances = mutableMapOf<String, Long>()

    fun onStart(node: NodeIdentity, stored: NodeList) {
        firstInstances.putIfAbsent(node.nodeId, node.instanceId)

        onLearned(node, stored, stored)
        requireNotOlder(node, stored)
    }

    /** The node was told a [list] and now goes by the [current] one. */
    fun onLearned(node: NodeIdentity, list: NodeList, current: NodeList) {
        val expected = contents.getOrPut(list.version) { list.nodes }
        if (list.nodes != expected) throw AssertionError("two lists have version ${list.version}: ${list.nodes} and $expected")

        val before = newest[node.instanceId]
        if (before == null || list.version > before.version) {
            if (before != null) for ((id, record) in before.nodes) {
                val now = list[id]?.instanceId
                if (!record.isUnregistered && now != record.instanceId) throw AssertionError("$id has the instance $now in version ${list.version}, but had ${record.instanceId}")
                if (record.state == NodeState.LEAVING && list[id]?.state == NodeState.ACTIVE) {
                    throw AssertionError("$id became active in version ${list.version} after leaving in version ${before.version}")
                }
            }
            newest[node.instanceId] = list
        }
        requireNotOlder(node, current)
    }

    /** The [receiver] is about to handle a message of [sender]. */
    fun requireMember(receiver: NodeIdentity, sender: NodeIdentity) {
        val record = newest[receiver.instanceId]?.get(sender.nodeId) ?: return

        if (record.isRemoved || !record.isUnregistered && record.instanceId != sender.instanceId) {
            throw AssertionError("${receiver.nodeId} accepts a message from ${sender.nodeId}, although its newest list says $record")
        }
    }

    /** An answer that counts towards a majority must not come from a node that has forgotten its earlier ones. */
    fun requireMemory(sender: NodeIdentity, message: ReplicaMessage) {
        val answer = (message as? ReplicaMessage.Raft)?.message
        val counts = answer is VoteResponse && answer.isGranted || answer is PreVoteResponse && answer.isGranted || answer is AppendEntriesSuccessResponse

        if (counts && firstInstances[sender.nodeId] != sender.instanceId) throw AssertionError("an answer of ${sender.nodeId} counts, although it has lost its data")
    }

    private fun requireNotOlder(node: NodeIdentity, current: NodeList) {
        val told = newest.getValue(node.instanceId)
        if (current.version < told.version) throw AssertionError("${node.nodeId} goes by version ${current.version} of the list, but was told version ${told.version}")
    }
}
