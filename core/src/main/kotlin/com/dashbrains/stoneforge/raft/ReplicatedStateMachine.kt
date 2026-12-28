package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.storage.AppliedState
import com.dashbrains.stoneforge.storage.GroupMembers
import io.microraft.impl.statemachine.InternalCommitAware
import io.microraft.statemachine.StateMachine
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
    private val newRanges: NewRanges,
    private val onApplyFailure: (Throwable) -> Unit,
    /** The members of the range as of the entry that is being applied. */
    private val currentMembers: () -> GroupMembers,
) : StateMachine, InternalCommitAware {

    private var failure: Throwable? = null

    override fun runOperation(commitIndex: Long, operation: Any): Any? {
        requireNoFailure()

        return when (operation) {
            is LogOperation -> applyOnce(commitIndex, operation)
            AppliedIndexQuery -> null
            else -> error("unknown operation ${operation.javaClass.name}")
        }
    }

    /**
     * MicroRaft applies a change of the members by itself. The index still has to move, because a snapshot
     * at this entry would otherwise claim more than the data holds.
     */
    override fun onInternalCommit(commitIndex: Long) {
        requireNoFailure()
        if (commitIndex > state.appliedIndex) stopOnFailure { state.applyEmpty(commitIndex) }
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

    /**
     * MicroRaft also calls this on every restart, usually when the data already covers the snapshot. A replica that
     * awaits its first data can have a snapshot too, which says where the log of a range starts that a split created.
     */
    override fun installSnapshot(commitIndex: Long, snapshotChunks: List<Any>) {
        requireNoFailure()
        if (commitIndex <= state.appliedIndex || state.awaitsData) return

        val files = stopOnFailure {
            val received = snapshotChunks.single() as? SnapshotContent.ReceivedData
            check(received != null && received.appliedIndex >= commitIndex) {
                "the data ends at entry ${state.appliedIndex}, before the snapshot at $commitIndex"
            }

            val following = received.following.associateBy { it.id }
            val foreign = received.following.filterNot { newRanges.isMember(it.id, it.firstMembers) }.mapTo(mutableSetOf()) { it.id }
            state.replaceWith(received.fileName?.let(receivedDirectory::resolve), received.appliedIndex, received.following, foreign, received.cutAt) { batch, range ->
                newRanges.putFirstState(batch, range, following.getValue(range.id).firstMembers)
            }
            received.fileNames.map(receivedDirectory::resolve)
        }

        delete(files)
    }

    /**
     * Installs the first data of a range that has none yet. MicroRaft knows nothing of it. It applies the log
     * from wherever it gets it, and this class skips the entries that the data already holds.
     */
    fun installFirst(data: FirstData) {
        requireNoFailure()
        val file = data.fileName?.let(receivedDirectory::resolve)

        stopOnFailure { state.fillWith(file, data.appliedIndex, data.end) }
        delete(listOfNotNull(file))
    }

    private fun delete(files: List<Path>) {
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
        if (operation is LogOperation.ApplyWrite) operation.record = null
        if (index <= state.appliedIndex) return null

        return stopOnFailure {
            when (operation) {
                is LogOperation.Change -> applyChange(index, operation)
                is LogOperation.MembersChange, LogOperation.NewTerm -> state.applyEmpty(index)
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
                if (change.key == state.range.start) state.applyEmpty(index) else split(index, change)
                ChangeResult.Done(WriteResult.Applied)
            }
        }
    }

    /** The new range is on the nodes that keep the old one at this entry, which is the same on every node. */
    private fun split(index: Long, split: LogOperation.Split) {
        val members = currentMembers().afterSplit()
        if (!newRanges.isMember(split.newRangeId, members)) return state.cutOff(index, split.key)

        state.split(index, split.key, split.newRangeId) { batch, range -> newRanges.putFirstState(batch, range, members) }
    }

    private fun <T> stopOnFailure(change: () -> T): T = try {
        change()
    } catch (cause: Throwable) {
        failure = cause
        onApplyFailure(cause)
        throw cause
    }
}
