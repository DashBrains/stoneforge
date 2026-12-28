package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.raft.ChangeResult
import com.dashbrains.stoneforge.raft.ReplicaMessage

/** Observations of the wire, separate from client history and the linearizability checker. */
internal class RangeTraffic {
    var remoteReads = 0
        private set
    var remoteWrites = 0
        private set
    var holderRefusals = 0
        private set
    var remoteMoved = 0
        private set
    var lostReports = 0
        private set

    var onSend: (String, String, Long, ReplicaMessage) -> Unit = { _, _, _, _ -> }

    fun sent(sender: SimulatedCluster.Node, to: String, rangeId: Long, message: ReplicaMessage) {
        if (message is ReplicaMessage.CallFailed && message.hadNoEffect && sender.replicas.ranges.none { it.id == rangeId }) holderRefusals++
        onSend(sender.id, to, rangeId, message)
    }

    fun lost(message: ReplicaMessage) {
        if (message is ReplicaMessage.Holdings) lostReports++
    }

    fun delivered(receiver: SimulatedCluster.Node, rangeId: Long, message: ReplicaMessage) {
        if (receiver.replicas.ranges.any { it.id == rangeId }) return

        when (message) {
            is ReplicaMessage.ReadAnswer -> remoteReads++
            is ReplicaMessage.ReadMoved -> remoteMoved++
            is ReplicaMessage.ChangeAnswer -> when (message.result) {
                is ChangeResult.Done -> remoteWrites++
                ChangeResult.KeysMoved -> remoteMoved++
            }
            else -> Unit
        }
    }
}
