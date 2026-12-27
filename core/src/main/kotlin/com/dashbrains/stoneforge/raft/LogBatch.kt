package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.entrySize
import io.microraft.model.impl.DefaultRaftModelFactory
import io.microraft.model.log.LogEntry
import io.microraft.model.message.AppendEntriesRequest

private val models = DefaultRaftModelFactory()

/**
 * Keeps the first entries, up to the one that brings them to [maxBytes]. MicroRaft limits a request
 * only by its number of entries, so large writes would make a message that no node accepts.
 *
 * The follower answers with the last entry it got, and the leader continues from there.
 */
internal fun AppendEntriesRequest.limitedTo(maxBytes: Int): AppendEntriesRequest {
    var size = 0L
    val count = logEntries.indexOfFirst { entry ->
        size += entry.sizeInBytes
        size >= maxBytes
    } + 1

    if (count == 0 || count == logEntries.size) return this

    return models.createAppendEntriesRequestBuilder()
        .setGroupId(groupId)
        .setSender(sender)
        .setTerm(term)
        .setPreviousLogTerm(previousLogTerm)
        .setPreviousLogIndex(previousLogIndex)
        .setCommitIndex(commitIndex)
        .setLogEntries(logEntries.take(count))
        .setQuerySequenceNumber(querySequenceNumber)
        .setFlowControlSequenceNumber(flowControlSequenceNumber)
        .build()
}

private val LogEntry.sizeInBytes: Long
    get() = when (val logged = operation as LogOperation) {
        is LogOperation.ApplyWrite -> logged.write.sizeInBytes
        is LogOperation.Split -> entrySize(logged.key, null)
        is LogOperation.MembersChange, LogOperation.NewTerm -> entrySize(Bytes.EMPTY, null)
    }
