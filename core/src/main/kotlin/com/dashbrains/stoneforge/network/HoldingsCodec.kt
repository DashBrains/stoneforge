package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.network.proto.RangeHoldingMessage
import com.dashbrains.stoneforge.network.proto.RangeHoldingsMessage
import com.dashbrains.stoneforge.raft.toByteString
import com.dashbrains.stoneforge.raft.toBytes
import com.dashbrains.stoneforge.raft.toRecord
import com.dashbrains.stoneforge.range.RangeHolding
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.KeyRange

/** The tag and the length of a report inside its message. */
private const val REPORT_OVERHEAD_BYTES = 8

/** Converts the reports about the ranges that a node holds. */
internal object HoldingsCodec {

    /** How many bytes [report] takes up in a message. */
    fun sizeOf(report: RangeHolding): Int = encode(report).serializedSize + REPORT_OVERHEAD_BYTES

    fun encode(message: NodeMessage.Holdings): RangeHoldingsMessage = RangeHoldingsMessage.newBuilder()
        .setIncarnation(message.incarnation)
        .setRevision(message.revision)
        .setPart(message.part)
        .setParts(message.parts)
        .setFull(message.full)
        .addAllReports(message.reports.map(::encode))
        .addAllRemoved(message.removed)
        .build()

    private fun encode(report: RangeHolding): RangeHoldingMessage {
        val encoded = RangeHoldingMessage.newBuilder()
            .setId(report.range.id)
            .setStart(report.range.start.toByteString())
            .setFirstMembers(report.firstMembers.toRecord())
            .setMembers(report.members.toRecord())
            .setMembersIndex(report.membersIndex)
            .setTerm(report.term)
        report.range.end?.let { encoded.setEnd(it.toByteString()) }
        report.leader?.let(encoded::setLeader)
        report.sizeBytes?.let(encoded::setSizeBytes)

        return encoded.build()
    }

    fun decode(message: RangeHoldingsMessage) = NodeMessage.Holdings(
        message.incarnation, message.revision, message.part, message.parts, message.full,
        message.reportsList.map(::decode), message.removedList.toSet(),
    )

    private fun decode(report: RangeHoldingMessage) = RangeHolding(
        range = KeyRange(report.id, report.start.toBytes(), if (report.hasEnd()) report.end.toBytes() else null),
        firstMembers = GroupMembers.of(report.firstMembers),
        members = GroupMembers.of(report.members),
        membersIndex = report.membersIndex,
        leader = if (report.hasLeader()) report.leader else null,
        term = report.term,
        sizeBytes = if (report.hasSizeBytes()) report.sizeBytes else null,
    )
}
