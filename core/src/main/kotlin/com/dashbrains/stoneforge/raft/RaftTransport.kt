package com.dashbrains.stoneforge.raft

import io.microraft.RaftEndpoint
import io.microraft.lifecycle.RaftNodeLifecycleAware
import io.microraft.model.message.AppendEntriesRequest
import io.microraft.model.message.PreVoteRequest
import io.microraft.model.message.RaftMessage
import io.microraft.transport.Transport

/**
 * Sends MicroRaft's messages and learns when it stops.
 *
 * While [mayElect] is false, the replica starts no election. MicroRaft first asks the others whether they would vote for
 * it, and this class drops those questions. Without the answers, MicroRaft goes no further.
 */
internal class RaftTransport(
    private val transport: ReplicaTransport,
    private val maxLogBatchBytes: Int,
    private val mayElect: () -> Boolean,
    private val onStopped: () -> Unit,
) : Transport, RaftNodeLifecycleAware {

    override fun send(target: RaftEndpoint, message: RaftMessage) {
        if (message is PreVoteRequest && !mayElect()) return

        val limited = if (message is AppendEntriesRequest) message.limitedTo(maxLogBatchBytes) else message
        transport.send(target.nodeId, ReplicaMessage.Raft(limited, target.asReplica.number))
    }

    override fun isReachable(endpoint: RaftEndpoint): Boolean = true

    override fun onRaftNodeTerminate() = onStopped()
}
