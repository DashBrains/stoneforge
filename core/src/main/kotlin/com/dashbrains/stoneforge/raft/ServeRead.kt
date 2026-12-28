package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.storage.OutsideRangeException
import java.util.concurrent.CompletionException

/** A forwarded read gets exactly the same checks and view as a read made at this replica. */
internal fun serveRead(replica: Replica, request: ReplicaMessage.ReadRequest, reply: (ReplicaMessage.Call) -> Unit) {
    val time = CallTime(request.ticksLeft)
    val read = when (val operation = request.read) {
        is RangeRead.Keys -> replica.getMany(operation.keys, request.consistency, time).thenApply(RangeReadResult::Values)
        is RangeRead.Page -> replica.scan(operation.scan, request.consistency, time).thenApply(RangeReadResult::Page)
        RangeRead.Nodes -> replica.readNodes(time).thenApply(RangeReadResult::Nodes)
    }

    read.whenComplete { result, exception ->
        val failure = (exception as? CompletionException)?.cause ?: exception
        val answer = when (failure) {
            null -> ReplicaMessage.ReadAnswer(request.callId, result)
            is OutsideRangeException -> ReplicaMessage.ReadMoved(request.callId)
            else -> ReplicaMessage.CallFailed(request.callId, hadNoEffect = true)
        }
        reply(answer)
    }
}
