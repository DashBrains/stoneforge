package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.raft.proto.ReceivedDataRecord
import com.dashbrains.stoneforge.raft.proto.ReceivedRangeRecord
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.ReceivedRange

/** Converts the note about received data that a node still has to install. */
internal object ReceivedDataCodec {

    fun encode(received: SnapshotContent.ReceivedData): ReceivedDataRecord {
        val record = ReceivedDataRecord.newBuilder().setAppliedIndex(received.appliedIndex)
        received.fileName?.let(record::setFile)
        received.cutAt?.let { record.setCutAt(it.toByteString()) }

        for (range in received.following) {
            val following = ReceivedRangeRecord.newBuilder()
                .setId(range.id)
                .setStart(range.start.toByteString())
                .setAppliedIndex(range.appliedIndex)
            range.fileName?.let(following::setFile)
            range.firstMembers?.let { following.setFirstMembers(it.toRecord()) }
            record.addFollowing(following)
        }

        return record.build()
    }

    fun decode(record: ReceivedDataRecord) = SnapshotContent.ReceivedData(
        appliedIndex = record.appliedIndex,
        fileName = if (record.hasFile()) record.file else null,
        following = record.followingList.map {
            ReceivedRange(
                it.id,
                it.start.toBytes(),
                it.appliedIndex,
                fileName = if (it.hasFile()) it.file else null,
                firstMembers = if (it.hasFirstMembers()) GroupMembers.of(it.firstMembers) else null,
            )
        },
        cutAt = if (record.hasCutAt()) record.cutAt.toBytes() else null,
    )
}
