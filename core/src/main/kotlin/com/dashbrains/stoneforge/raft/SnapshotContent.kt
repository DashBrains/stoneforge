package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.storage.ReceivedRange

/**
 * What a Raft snapshot holds. The applied data already is the snapshot, so MicroRaft keeps and
 * exchanges only this marker, and [DataReceiver] fetches the data itself when a node needs it.
 */
internal sealed interface SnapshotContent {
    /** This node's own data covers the snapshot. */
    data object AppliedData : SnapshotContent

    /**
     * Another node's data as of [appliedIndex], which waits in [fileName]. That is `null` if there are
     * no entries. If the range was cut meanwhile, the data of the [following] ranges came along. It ends at [cutAt]
     * if the other node did not hold all of them.
     */
    data class ReceivedData(
        val appliedIndex: Long,
        val fileName: String?,
        val following: List<ReceivedRange> = emptyList(),
        val cutAt: Bytes? = null,
    ) : SnapshotContent {

        val fileNames: List<String> get() = listOfNotNull(fileName) + following.mapNotNull { it.fileName }
    }
}

/**
 * The data that a node gets when it becomes a member of a range, as of [appliedIndex]. The range ends at [end] on
 * the node that sent it. The data waits in [fileName], which is `null` if there are no entries.
 */
internal data class FirstData(val appliedIndex: Long, val fileName: String?, val end: Bytes?)
