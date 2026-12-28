package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.ScanPage
import com.dashbrains.stoneforge.network.proto.DataEntry
import com.dashbrains.stoneforge.network.proto.RangeHoldingMessage
import com.dashbrains.stoneforge.network.proto.RangeHoldingsMessage
import com.dashbrains.stoneforge.network.proto.RangeReadAnswerMessage
import com.dashbrains.stoneforge.network.proto.RangeReadKeys
import com.dashbrains.stoneforge.network.proto.RangeReadPage
import com.dashbrains.stoneforge.network.proto.RangeReadRequestMessage
import com.dashbrains.stoneforge.network.proto.RangeReadScan
import com.dashbrains.stoneforge.network.proto.RangeReadValue
import com.dashbrains.stoneforge.network.proto.RangeReadValues
import com.dashbrains.stoneforge.raft.CALL_TICKS
import com.dashbrains.stoneforge.raft.MAX_REMOTE_READ_KEYS
import com.dashbrains.stoneforge.raft.RangeRead
import com.dashbrains.stoneforge.raft.RangeReadResult
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.raft.toByteString
import com.dashbrains.stoneforge.raft.toBytes
import com.dashbrains.stoneforge.range.RangeHolding
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.KeyRange

internal object RangeMessageCodec {
    fun holdingSize(report: RangeHolding): Int = encode(report).serializedSize + 8

    fun encode(message: ReplicaMessage.Holdings): RangeHoldingsMessage = RangeHoldingsMessage.newBuilder()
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
            .setAppliedIndex(report.appliedIndex)
            .setMembers(report.members.toRecord())
            .setMembersIndex(report.membersIndex)
            .setTerm(report.term)
        report.range.end?.let { encoded.setEnd(it.toByteString()) }
        report.leader?.let(encoded::setLeader)

        return encoded.build()
    }

    fun decode(message: RangeHoldingsMessage): ReplicaMessage.Holdings {
        val reports = message.reportsList.map {
            val bounds = KeyRange(it.id, it.start.toBytes(), if (it.hasEnd()) it.end.toBytes() else null)
            RangeHolding(bounds, it.appliedIndex, GroupMembers.of(it.members), it.membersIndex, if (it.hasLeader()) it.leader else null, it.term)
        }

        return ReplicaMessage.Holdings(message.incarnation, message.revision, message.part, message.parts, message.full, reports, message.removedList.toSet())
    }

    fun encode(request: ReplicaMessage.ReadRequest): RangeReadRequestMessage {
        val consistency = when (request.consistency) {
            Consistency.STRONG -> RangeReadRequestMessage.Consistency.STRONG
            Consistency.BEST_EFFORT -> RangeReadRequestMessage.Consistency.BEST_EFFORT
            Consistency.EVENTUAL -> RangeReadRequestMessage.Consistency.EVENTUAL
        }
        val message = RangeReadRequestMessage.newBuilder().setCallId(request.callId).setConsistency(consistency).setTicksLeft(request.ticksLeft)
        when (val read = request.read) {
            is RangeRead.Keys -> message.setKeys(RangeReadKeys.newBuilder().addAllKeys(read.keys.map { it.toByteString() }))
            is RangeRead.Page -> {
                val scan = RangeReadScan.newBuilder().setStart(read.scan.start.toByteString()).setLimit(read.scan.limit)
                read.scan.end?.let { scan.setEnd(it.toByteString()) }
                message.setScan(scan)
            }
        }

        return message.build()
    }

    fun decode(request: RangeReadRequestMessage): ReplicaMessage.ReadRequest {
        require(request.ticksLeft in 1..CALL_TICKS) { "invalid read deadline" }
        val consistency = when (request.consistency) {
            RangeReadRequestMessage.Consistency.STRONG -> Consistency.STRONG
            RangeReadRequestMessage.Consistency.BEST_EFFORT -> Consistency.BEST_EFFORT
            RangeReadRequestMessage.Consistency.EVENTUAL -> Consistency.EVENTUAL
            else -> throw IllegalArgumentException("unknown read consistency")
        }
        val read = when (request.readCase) {
            RangeReadRequestMessage.ReadCase.KEYS -> {
                require(request.keys.keysCount in 1..MAX_REMOTE_READ_KEYS) { "invalid number of keys in the read" }
                RangeRead.Keys(request.keys.keysList.map { it.toBytes() })
            }
            RangeReadRequestMessage.ReadCase.SCAN -> request.scan.run {
                RangeRead.Page(Scan(start.toBytes(), if (hasEnd()) end.toBytes() else null, limit))
            }
            else -> throw IllegalArgumentException("unknown read operation")
        }

        return ReplicaMessage.ReadRequest(request.callId, consistency, request.ticksLeft, read)
    }

    fun encode(answer: ReplicaMessage.ReadAnswer): RangeReadAnswerMessage {
        val message = RangeReadAnswerMessage.newBuilder().setCallId(answer.callId)
        when (val result = answer.result) {
            is RangeReadResult.Values -> {
                val values = result.values.map { value ->
                    RangeReadValue.newBuilder().apply { value?.let { setValue(it.toByteString()) } }.build()
                }
                message.setValues(RangeReadValues.newBuilder().addAllValues(values))
            }
            is RangeReadResult.Page -> {
                val page = RangeReadPage.newBuilder().addAllEntries(result.page.entries.map { (key, value) ->
                    DataEntry.newBuilder().setKey(key.toByteString()).setValue(value.toByteString()).build()
                })
                result.page.nextKey?.let { page.setNextKey(it.toByteString()) }
                message.setPage(page)
            }
        }

        return message.build()
    }

    fun decode(answer: RangeReadAnswerMessage): ReplicaMessage.ReadAnswer {
        val result = when (answer.resultCase) {
            RangeReadAnswerMessage.ResultCase.VALUES -> RangeReadResult.Values(
                answer.values.valuesList.map { if (it.hasValue()) it.value.toBytes() else null },
            )
            RangeReadAnswerMessage.ResultCase.PAGE -> answer.page.run {
                RangeReadResult.Page(ScanPage(entriesList.map { Entry(it.key.toBytes(), it.value.toBytes()) }, if (hasNextKey()) nextKey.toBytes() else null))
            }
            else -> throw IllegalArgumentException("unknown read result")
        }

        return ReplicaMessage.ReadAnswer(answer.callId, result)
    }
}
