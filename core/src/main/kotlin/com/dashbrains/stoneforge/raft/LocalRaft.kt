package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.StoreException
import io.microraft.MembershipChangeMode
import io.microraft.Ordered
import io.microraft.QueryPolicy
import io.microraft.RaftNode
import io.microraft.exception.CannotReplicateException
import io.microraft.exception.MismatchingRaftGroupMembersCommitIndexException
import io.microraft.exception.NotLeaderException
import java.time.Duration
import java.util.Optional
import java.util.concurrent.CompletableFuture

/** What this node can do by itself, without passing anything on to the leader. */
internal class LocalRaft(private val node: RaftNode) {

    val leaderId: String? get() = node.term.leaderEndpoint?.nodeId
    val termNumber: Int get() = node.term.term

    /** Works only while this node leads. Fails with [StoreException.Unavailable] only if the change had no effect. */
    fun replicate(change: LogOperation.Change): CompletableFuture<ChangeResult> {
        val result = CompletableFuture<ChangeResult>()

        node.replicate<ChangeResult>(change).whenComplete { ordered, cause ->
            if (cause == null) result.complete(ordered.result) else result.completeExceptionally(failureOfChange(cause))
        }

        return result
    }

    /**
     * Changes the part of [member] in this range, and completes once that is committed. It works only while this
     * node leads and the members are still those of the entry at [membersIndex]. It fails like [replicate].
     */
    fun changeMember(member: ReplicaId, mode: MembershipChangeMode, membersIndex: Long): CompletableFuture<Unit> {
        val result = CompletableFuture<Unit>()

        node.changeMembership(member, mode, membersIndex).whenComplete { _, cause ->
            if (cause == null) result.complete(Unit) else result.completeExceptionally(failureOfChange(cause))
        }

        return result
    }

    private fun failureOfChange(cause: Throwable): StoreException = when (cause) {
        // MicroRaft reports these only for a change it never logged. A leader that steps down
        // fails its logged changes as indeterminate before a new leader can overwrite them.
        is NotLeaderException, is CannotReplicateException, is MismatchingRaftGroupMembersCommitIndexException -> StoreException.Unavailable(cause)
        else -> StoreException.OutcomeUnknown(cause)
    }

    /** Works only if a majority confirms that this node still leads. A node that has applied the log up to the returned index is current. */
    fun confirmLead(): CompletableFuture<Ordered<Any?>> =
        node.query(AppliedIndexQuery, QueryPolicy.LINEARIZABLE, Optional.empty(), Optional.empty())

    /** Completes once this node has applied the log up to [index], and fails if that takes longer than [wait]. */
    fun awaitApplied(index: Long, wait: Duration): CompletableFuture<Ordered<Any?>> =
        node.query(AppliedIndexQuery, QueryPolicy.EVENTUAL_CONSISTENCY, Optional.of(index), Optional.of(wait))
}
