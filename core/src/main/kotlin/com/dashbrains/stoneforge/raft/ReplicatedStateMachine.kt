package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.storage.AppliedState
import com.dashbrains.stoneforge.storage.KeyRange
import io.microraft.statemachine.StateMachine
import org.rocksdb.WriteBatch
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.function.Consumer

private val logger = LoggerFactory.getLogger(ReplicatedStateMachine::class.java)

/**
 * Applies committed log entries to [state]. Reads of user data do not pass through here.
 *
 * MicroRaft logs an exception from [runOperation] and moves on to the next entry, which would
 * leave this replica missing a write that the others have. After a failed apply this class
 * refuses all further work and calls [onApplyFailure], which must stop the node.
 */
internal class ReplicatedStateMachine(
    private val state: AppliedState,
    private val receivedDirectory: Path,
    /** Adds what the Raft group of a new range starts with. */
    private val addRaftState: (WriteBatch, KeyRange) -> Unit,
    private val onApplyFailure: (Throwable) -> Unit,
) : StateMachine {

    private var failure: Throwable? = null

    override fun runOperation(commitIndex: Long, operation: Any): Any? {
        requireNoFailure()

        return when (operation) {
            is LogOperation -> applyOnce(commitIndex, operation)
            AppliedIndexQuery -> null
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

        val files = stopOnFailure {
            val received = snapshotChunks.single() as? SnapshotContent.ReceivedData
            check(received != null && received.appliedIndex >= commitIndex) {
                "the data ends at entry ${state.appliedIndex}, before the snapshot at $commitIndex"
            }

            state.replaceWith(received.fileName?.let(receivedDirectory::resolve), received.appliedIndex, received.following, addRaftState)
            received.fileNames.map(receivedDirectory::resolve)
        }

        try {
            files.forEach(Files::deleteIfExists)
        } catch (cause: IOException) {
            logger.warn("could not delete received files, the next transfer tries again", cause)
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
                is LogOperation.Change -> applyChange(index, operation)
                LogOperation.NewTerm -> state.applyEmpty(index)
            }
        }
    }

    /** The range can have lost a key of the change to a split that is earlier in the log. */
    private fun applyChange(index: Long, change: LogOperation.Change): ChangeResult {
        if (change.keys.any { it !in state.range }) {
            state.applyEmpty(index)
            return ChangeResult.KeysMoved
        }

        return when (change) {
            is LogOperation.ApplyWrite -> ChangeResult.Done(state.apply(index, change.write))
            is LogOperation.Split -> {
                if (change.key == state.range.start) state.applyEmpty(index) else state.split(index, change.key, change.newRangeId, addRaftState)
                ChangeResult.Done(WriteResult.Applied)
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
