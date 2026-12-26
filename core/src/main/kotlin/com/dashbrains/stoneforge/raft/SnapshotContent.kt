package com.dashbrains.stoneforge.raft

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
     * no entries. If the range was cut meanwhile, the data of the [following] ranges came along.
     */
    data class ReceivedData(val appliedIndex: Long, val fileName: String?, val following: List<ReceivedRange> = emptyList()) : SnapshotContent {

        val fileNames: List<String> get() = listOfNotNull(fileName) + following.mapNotNull { it.fileName }
    }
}
