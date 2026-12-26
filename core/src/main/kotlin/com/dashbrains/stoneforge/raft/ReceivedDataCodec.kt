package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.raft.proto.ReceivedDataRecord
import com.dashbrains.stoneforge.raft.proto.ReceivedRangeRecord
import com.dashbrains.stoneforge.storage.ReceivedRange

/** Converts the note about received data that a node still has to install. */
internal object ReceivedDataCodec {

    fun encode(received: SnapshotContent.ReceivedData): ReceivedDataRecord {
        val record = ReceivedDataRecord.newBuilder().setAppliedIndex(received.appliedIndex)
        received.fileName?.let(record::setFile)

        for (range in received.following) {
            val following = ReceivedRangeRecord.newBuilder()
                .setId(range.id)
                .setStart(range.start.toByteString())
                .setAppliedIndex(range.appliedIndex)
            range.fileName?.let(following::setFile)
            record.addFollowing(following)
        }

        return record.build()
    }

    fun decode(record: ReceivedDataRecord) = SnapshotContent.ReceivedData(
        appliedIndex = record.appliedIndex,
        fileName = if (record.hasFile()) record.file else null,
        following = record.followingList.map { ReceivedRange(it.id, it.start.toBytes(), it.appliedIndex, if (it.hasFile()) it.file else null) },
    )
}
