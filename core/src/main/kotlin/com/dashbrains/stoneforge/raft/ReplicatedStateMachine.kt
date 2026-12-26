package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.storage.AppliedState
import io.microraft.statemachine.StateMachine
import java.util.function.Consumer

/**
 * Applies committed log entries to [state] and answers reads from it.
 *
 * MicroRaft logs an exception from [runOperation] and moves on to the next entry, which would
 * leave this replica missing a write that the others have. After a failed apply this class
 * refuses all further work and calls [onApplyFailure], which must stop the node.
 */
internal class ReplicatedStateMachine(
    private val state: AppliedState,
    private val onApplyFailure: (Throwable) -> Unit,
) : StateMachine {

    private var failure: Throwable? = null

    override fun runOperation(commitIndex: Long, operation: Any): Any? {
        failure?.let { throw IllegalStateException("this replica stopped after a failed apply", it) }

        return when (operation) {
            is LogOperation -> applyOnce(commitIndex, operation)
            is ReadOperation.Get -> state.get(operation.key)
            is ReadOperation.ReadPage -> state.scan(operation.scan)
            else -> error("unknown operation ${operation.javaClass.name}")
        }
    }

    override fun getNewTermOperation(): Any = LogOperation.NewTerm

    /**
     * Offers one empty chunk, which [RocksRaftStore] refuses. MicroRaft then stops the node and fails
     * every waiting call. If this method threw instead, the node would retry forever and callers would hang.
     */
    override fun takeSnapshot(commitIndex: Long, snapshotChunkConsumer: Consumer<Any>) = snapshotChunkConsumer.accept(Unit)

    override fun installSnapshot(commitIndex: Long, snapshotChunks: List<Any>) =
        throw UnsupportedOperationException("snapshots are not implemented")

    /** Skips entries that were applied before a restart, because MicroRaft replays the whole log. */
    private fun applyOnce(index: Long, operation: LogOperation): Any? {
        if (index <= state.appliedIndex) return null

        try {
            return when (operation) {
                is LogOperation.ApplyWrite -> state.apply(index, operation.write)
                LogOperation.NewTerm -> state.applyEmpty(index)
            }
        } catch (cause: Throwable) {
            failure = cause
            onApplyFailure(cause)
            throw cause
        }
    }
}
