package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.raft.proto.ClusterNodeRecord
import com.dashbrains.stoneforge.storage.AppliedState
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.KeyRange

/** What one node has of one range at the end of a test. */
internal data class FinalReplica(val nodeId: String, val index: Long, val committed: GroupMembers, val effective: GroupMembers, val entries: List<Entry>)

/** The replicas of every range on the nodes that run, the range with the list of nodes included. */
internal fun SimulatedCluster.finalReplicas(): Map<KeyRange, List<FinalReplica>> = runningNodes.filter { it.isRunning }.flatMap { node ->
    node.held.map { replica ->
        val range = replica.range
        val page = AppliedState(node.database, range).scan(Scan(range.start, range.end, limit = 1_000))

        range to FinalReplica(node.id, replica.appliedIndex, replica.committedMembers, replica.effectiveMembers, page.entries)
    }
}.groupBy({ it.first }, { it.second })

/** The nodes draw the instance ID of a new data directory themselves, so two runs of the same seed differ in the list of nodes. */
internal fun Map<KeyRange, List<FinalReplica>>.withoutInstanceIds(): Map<KeyRange, List<FinalReplica>> = mapValues { (range, replicas) ->
    if (range.isCluster) replicas.map { replica -> replica.copy(entries = replica.entries.map(::withoutInstanceId)) } else replicas
}

private fun withoutInstanceId(entry: Entry): Entry {
    val record = ClusterNodeRecord.parseFrom(entry.value.toByteArray()).toBuilder().clearInstanceId().build()

    return entry.copy(value = Bytes.of(record.toByteArray()))
}

/** Whether exactly the voters of a range have it, and have all applied the same entries. */
internal fun List<FinalReplica>.isComplete(voterCount: Int): Boolean {
    val holders = map { it.nodeId }.toSet()
    val members = first().committed

    return size == voterCount && members.nodeIds == holders && members.votingNodeIds == holders &&
        all { it.committed == members && it.effective == members } && map { it.index }.toSet().size == 1
}

/** Everything on the disk of the node, whichever range it belongs to. */
internal fun contentsOf(node: SimulatedNode): List<Entry> =
    AppliedState(node.database, KeyRange.ALL).scan(Scan(Bytes.EMPTY, end = null, limit = 1_000)).entries
