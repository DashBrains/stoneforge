package com.dashbrains.stoneforge.raft

import io.microraft.RaftEndpoint
import io.microraft.lifecycle.RaftNodeLifecycleAware
import io.microraft.model.message.AppendEntriesRequest
import io.microraft.model.message.RaftMessage
import io.microraft.transport.Transport

/** Sends MicroRaft's messages and learns when it stops. */
internal class RaftTransport(
    private val transport: ReplicaTransport,
    private val maxLogBatchBytes: Int,
    private val onStopped: () -> Unit,
) : Transport, RaftNodeLifecycleAware {

    override fun send(target: RaftEndpoint, message: RaftMessage) {
        val limited = if (message is AppendEntriesRequest) message.limitedTo(maxLogBatchBytes) else message
        transport.send(target.nodeId, ReplicaMessage.Raft(limited))
    }

    override fun isReachable(endpoint: RaftEndpoint): Boolean = true

    override fun onRaftNodeTerminate() = onStopped()
}
