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

    /** Works only if a majority confirms that this node still leads. */
    fun <T> readAsLeader(operation: ReadOperation): CompletableFuture<Ordered<T>> =
        node.query(operation, QueryPolicy.LINEARIZABLE, Optional.empty(), Optional.empty())

    /**
     * Reads once this node has applied the log up to [index], and fails if that takes longer than [wait].
     * MicroRaft keeps the answer in memory until [wait] is over, even if it came long before, so keep that short.
     */
    fun <T> readOnceApplied(operation: ReadOperation, index: Long, wait: Duration): CompletableFuture<Ordered<T>> =
        node.query(operation, QueryPolicy.EVENTUAL_CONSISTENCY, Optional.of(index), Optional.of(wait))

    fun <T> readOwnData(operation: ReadOperation): CompletableFuture<T> {
        val result = CompletableFuture<T>()

        node.query<T>(operation, QueryPolicy.EVENTUAL_CONSISTENCY, Optional.empty(), Optional.empty()).whenComplete { ordered, cause ->
            if (cause == null) result.complete(ordered.result) else result.completeExceptionally(StoreException.Unavailable(cause))
        }

        return result
    }
}
