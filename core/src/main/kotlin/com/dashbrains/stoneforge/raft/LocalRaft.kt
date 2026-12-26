package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import io.microraft.Ordered
import io.microraft.QueryPolicy
import io.microraft.RaftNode
import io.microraft.exception.CannotReplicateException
import io.microraft.exception.NotLeaderException
import java.time.Duration
import java.util.Optional
import java.util.concurrent.CompletableFuture

/** What this node can do by itself, without passing anything on to the leader. */
internal class LocalRaft(private val node: RaftNode) {

    val leaderId: String? get() = node.term.leaderEndpoint?.nodeId

    /** Works only while this node leads. Fails with [StoreException.Unavailable] only if the write had no effect. */
    fun replicate(write: Write): CompletableFuture<WriteResult> {
        val result = CompletableFuture<WriteResult>()

        node.replicate<WriteResult>(LogOperation.ApplyWrite(write)).whenComplete { ordered, cause ->
            when (cause) {
                null -> result.complete(ordered.result)
                // MicroRaft reports these only for a write it never logged. A leader that steps down
                // fails its logged writes as indeterminate before a new leader can overwrite them.
                is NotLeaderException, is CannotReplicateException -> result.completeExceptionally(StoreException.Unavailable(cause))
                else -> result.completeExceptionally(StoreException.OutcomeUnknown(cause))
            }
        }

        return result
    }

    /** Works only if a majority confirms that this node still leads. A node that has applied the log up to the returned index is current. */
    fun confirmLead(): CompletableFuture<Ordered<Any?>> =
        node.query(AppliedIndexQuery, QueryPolicy.LINEARIZABLE, Optional.empty(), Optional.empty())

    /** Completes once this node has applied the log up to [index], and fails if that takes longer than [wait]. */
    fun awaitApplied(index: Long, wait: Duration): CompletableFuture<Ordered<Any?>> =
        node.query(AppliedIndexQuery, QueryPolicy.EVENTUAL_CONSISTENCY, Optional.of(index), Optional.of(wait))
}
