package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.storage.AppliedState
import io.microraft.statemachine.StateMachine
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.function.Consumer

private val logger = LoggerFactory.getLogger(ReplicatedStateMachine::class.java)

/**
 * Applies committed log entries to [state] and answers reads from it.
 *
 * MicroRaft logs an exception from [runOperation] and moves on to the next entry, which would
 * leave this replica missing a write that the others have. After a failed apply this class
 * refuses all further work and calls [onApplyFailure], which must stop the node.
 */
internal class ReplicatedStateMachine(
    private val state: AppliedState,
    private val receivedDirectory: Path,
    private val onApplyFailure: (Throwable) -> Unit,
) : StateMachine {

    private var failure: Throwable? = null

    override fun runOperation(commitIndex: Long, operation: Any): Any? {
        requireNoFailure()

        return when (operation) {
            is LogOperation -> applyOnce(commitIndex, operation)
            is ReadOperation.Get -> state.get(operation.key)
            is ReadOperation.GetMany -> state.getMany(operation.keys)
            is ReadOperation.ReadPage -> state.scan(operation.scan)
            ReadOperation.Nothing -> null
            else -> error("unknown operation ${operation.javaClass.name}")
        }
    }

    override fun getNewTermOperation(): Any = LogOperation.NewTerm

    /**
     * Costs nothing, because the applied data already is the snapshot. After a failed apply the
     * data ends before [commitIndex], and MicroRaft would delete the log entries that repair it.
     */
    override fun takeSnapshot(commitIndex: Long, snapshotChunkConsumer: Consumer<Any>) {
        requireNoFailure()
        snapshotChunkConsumer.accept(SnapshotContent.AppliedData)
    }

    /** MicroRaft also calls this on every restart, usually when the data already covers the snapshot. */
    override fun installSnapshot(commitIndex: Long, snapshotChunks: List<Any>) {
        requireNoFailure()
        if (commitIndex <= state.appliedIndex) return

        val file = stopOnFailure {
            val received = snapshotChunks.single() as? SnapshotContent.ReceivedData
            check(received != null && received.appliedIndex >= commitIndex) {
                "the data ends at entry ${state.appliedIndex}, before the snapshot at $commitIndex"
            }

            received.fileName?.let(receivedDirectory::resolve).also { state.replaceWith(it, received.appliedIndex) }
        }

        try {
            file?.let(Files::deleteIfExists)
        } catch (cause: IOException) {
            logger.warn("could not delete {}, the next transfer tries again", file, cause)
        }
    }

    private fun requireNoFailure() {
        failure?.let { throw IllegalStateException("this replica stopped after a failed apply", it) }
    }

    /** Skips entries the data already holds. MicroRaft replays its log after a restart, and received data can be ahead of it. */
    private fun applyOnce(index: Long, operation: LogOperation): Any? {
        if (index <= state.appliedIndex) return null

        return stopOnFailure {
            when (operation) {
                is LogOperation.ApplyWrite -> state.apply(index, operation.write)
                LogOperation.NewTerm -> state.applyEmpty(index)
            }
        }
    }

    private fun <T> stopOnFailure(change: () -> T): T = try {
        change()
    } catch (cause: Throwable) {
        failure = cause
        onApplyFailure(cause)
        throw cause
    }
}
