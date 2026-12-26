package com.dashbrains.stoneforge.raft

/**
 * What a Raft snapshot holds. The applied data already is the snapshot, so MicroRaft keeps and
 * exchanges only this marker, and [DataReceiver] fetches the data itself when a node needs it.
 */
internal sealed interface SnapshotContent {
    /** This node's own data covers the snapshot. */
    data object AppliedData : SnapshotContent

    /** Another node's data as of [appliedIndex], which waits in [fileName]. That is `null` if there are no entries. */
    data class ReceivedData(val appliedIndex: Long, val fileName: String?) : SnapshotContent
}
