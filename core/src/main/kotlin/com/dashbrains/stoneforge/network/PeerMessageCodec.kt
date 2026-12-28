package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.network.proto.CallFailedMessage
import com.dashbrains.stoneforge.network.proto.DataEntry
import com.dashbrains.stoneforge.network.proto.DataExpiredMessage
import com.dashbrains.stoneforge.network.proto.DataMessage
import com.dashbrains.stoneforge.network.proto.DataRequestMessage
import com.dashbrains.stoneforge.network.proto.KeysMovedMessage
import com.dashbrains.stoneforge.network.proto.PeerMessage
import com.dashbrains.stoneforge.network.proto.ReadIndexMessage
import com.dashbrains.stoneforge.network.proto.ReadIndexRequestMessage
import com.dashbrains.stoneforge.network.proto.SplitRequestMessage
import com.dashbrains.stoneforge.network.proto.WriteAnswerMessage
import com.dashbrains.stoneforge.network.proto.WriteRequestMessage
import com.dashbrains.stoneforge.raft.ChangeResult
import com.dashbrains.stoneforge.raft.LogOperation
import com.dashbrains.stoneforge.raft.LogRecordCodec
import com.dashbrains.stoneforge.raft.Move
import com.dashbrains.stoneforge.raft.Removal
import com.dashbrains.stoneforge.raft.Replacement
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.raft.toByteString
import com.dashbrains.stoneforge.raft.toBytes
import com.dashbrains.stoneforge.storage.DataScope
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.StatePart

/** Converts what replicas send each other to and from the messages on the network. */
internal object PeerMessageCodec {

    fun encode(rangeId: Long, message: ReplicaMessage): PeerMessage {
        val encoded = PeerMessage.newBuilder().setRangeId(rangeId)

        when (message) {
            is ReplicaMessage.ReadRequest -> encoded.setRangeReadRequest(RangeMessageCodec.encode(message))
            is ReplicaMessage.ReadAnswer -> encoded.setRangeReadAnswer(RangeMessageCodec.encode(message))
            is ReplicaMessage.ReadMoved -> encoded.setRangeReadMoved(KeysMovedMessage.newBuilder().setCallId(message.callId))
            is ReplicaMessage.Raft -> encoded.setRaft(RaftMessageCodec.encode(message.message, message.receiver))
            is ReplicaMessage.DataRequest -> encoded.setDataRequest(encode(message))
            is ReplicaMessage.Data -> encoded.setData(encode(message))
            is ReplicaMessage.DataExpired -> encoded.setDataExpired(DataExpiredMessage.newBuilder().setTransferId(message.transferId))
            is ReplicaMessage.ChangeRequest -> encode(message, encoded)
            is ReplicaMessage.ChangeAnswer -> encode(message, encoded)
            is ReplicaMessage.MembersRequest -> when (val plan = message.plan) {
                is Replacement -> encoded.setReplacementRequest(ReplacementMessageCodec.encode(message, plan))
                is Move -> encoded.setMoveRequest(ReplacementMessageCodec.encode(message, plan))
                is Removal -> encoded.setRemovalRequest(ReplacementMessageCodec.encode(message, plan))
            }
            is ReplicaMessage.MembersAnswer -> encoded.setReplacementAnswer(ReplacementMessageCodec.encode(message))
            is ReplicaMessage.ReadIndexRequest -> encoded.setReadIndexRequest(ReadIndexRequestMessage.newBuilder().setCallId(message.callId))
            is ReplicaMessage.ReadIndex -> encoded.setReadIndex(
                ReadIndexMessage.newBuilder().setCallId(message.callId).setIndex(message.index),
            )
            is ReplicaMessage.CallFailed -> encoded.setCallFailed(
                CallFailedMessage.newBuilder().setCallId(message.callId).setHadNoEffect(message.hadNoEffect),
            )
        }

        return encoded.build()
    }

    /** Throws an [IllegalArgumentException] for a message this version does not know. */
    fun decode(from: String, message: PeerMessage): ReplicaMessage = when (message.contentCase) {
        PeerMessage.ContentCase.RANGE_READ_REQUEST -> RangeMessageCodec.decode(message.rangeReadRequest)
        PeerMessage.ContentCase.RANGE_READ_ANSWER -> RangeMessageCodec.decode(message.rangeReadAnswer)
        PeerMessage.ContentCase.RANGE_READ_MOVED -> ReplicaMessage.ReadMoved(message.rangeReadMoved.callId)
        PeerMessage.ContentCase.RAFT -> ReplicaMessage.Raft(RaftMessageCodec.decode(from, message.rangeId, message.raft), message.raft.receiverNumber)
        PeerMessage.ContentCase.DATA_REQUEST -> message.dataRequest.run {
            val scope = if (onlyThisRange) DataScope.ONLY_RANGE else if (acceptsLess) DataScope.WHAT_IS_HELD else DataScope.ALL
            ReplicaMessage.DataRequest(transferId, start.toBytes(), if (hasEnd()) end.toBytes() else null, scope)
        }
        PeerMessage.ContentCase.DATA -> decode(message.data)
        PeerMessage.ContentCase.DATA_EXPIRED -> ReplicaMessage.DataExpired(message.dataExpired.transferId)
        PeerMessage.ContentCase.WRITE_REQUEST -> message.writeRequest.run {
            ReplicaMessage.ChangeRequest(callId, LogOperation.ApplyWrite(LogRecordCodec.fromRecord(write)))
        }
        PeerMessage.ContentCase.SPLIT_REQUEST -> message.splitRequest.run { ReplicaMessage.ChangeRequest(callId, LogRecordCodec.fromRecord(split)) }
        PeerMessage.ContentCase.WRITE_ANSWER -> decode(message.writeAnswer)
        PeerMessage.ContentCase.KEYS_MOVED -> ReplicaMessage.ChangeAnswer(message.keysMoved.callId, ChangeResult.KeysMoved)
        PeerMessage.ContentCase.REPLACEMENT_REQUEST -> ReplacementMessageCodec.decode(message.replacementRequest)
        PeerMessage.ContentCase.REPLACEMENT_ANSWER -> ReplacementMessageCodec.decode(message.replacementAnswer)
        PeerMessage.ContentCase.MOVE_REQUEST -> ReplacementMessageCodec.decode(message.moveRequest)
        PeerMessage.ContentCase.REMOVAL_REQUEST -> ReplacementMessageCodec.decode(message.removalRequest)
        PeerMessage.ContentCase.READ_INDEX_REQUEST -> ReplicaMessage.ReadIndexRequest(message.readIndexRequest.callId)
        PeerMessage.ContentCase.READ_INDEX -> message.readIndex.run { ReplicaMessage.ReadIndex(callId, index) }
        PeerMessage.ContentCase.CALL_FAILED -> message.callFailed.run { ReplicaMessage.CallFailed(callId, hadNoEffect) }
        PeerMessage.ContentCase.NODE_LIST, PeerMessage.ContentCase.RANGE_HOLDINGS, PeerMessage.ContentCase.RANGE_HOLDINGS_ACK,
        PeerMessage.ContentCase.CONTENT_NOT_SET, null -> throw IllegalArgumentException("unknown message from $from")
    }

    private fun encode(request: ReplicaMessage.DataRequest): DataRequestMessage {
        val encoded = DataRequestMessage.newBuilder().setTransferId(request.transferId).setStart(request.start.toByteString())
            .setOnlyThisRange(request.scope == DataScope.ONLY_RANGE)
            .setAcceptsLess(request.scope == DataScope.WHAT_IS_HELD)
        request.end?.let { encoded.setEnd(it.toByteString()) }

        return encoded.build()
    }

    private fun encode(request: ReplicaMessage.ChangeRequest, encoded: PeerMessage.Builder) = when (val change = request.change) {
        is LogOperation.ApplyWrite -> encoded.setWriteRequest(
            WriteRequestMessage.newBuilder().setCallId(request.callId).setWrite(LogRecordCodec.toRecord(change.write)),
        )
        is LogOperation.Split -> encoded.setSplitRequest(
            SplitRequestMessage.newBuilder().setCallId(request.callId).setSplit(LogRecordCodec.toRecord(change)),
        )
    }

    private fun encode(answer: ReplicaMessage.ChangeAnswer, encoded: PeerMessage.Builder) = when (val result = answer.result) {
        ChangeResult.KeysMoved -> encoded.setKeysMoved(KeysMovedMessage.newBuilder().setCallId(answer.callId))
        is ChangeResult.Done -> {
            val done = WriteAnswerMessage.newBuilder().setCallId(answer.callId)
            (result.result as? WriteResult.ConditionFailed)?.let { done.setFailedCondition(it.key.toByteString()) }
            encoded.setWriteAnswer(done)
        }
    }

    private fun decode(answer: WriteAnswerMessage): ReplicaMessage.ChangeAnswer {
        val result = if (answer.hasFailedCondition()) WriteResult.ConditionFailed(answer.failedCondition.toBytes()) else WriteResult.Applied

        return ReplicaMessage.ChangeAnswer(answer.callId, ChangeResult.Done(result))
    }

    private fun encode(data: ReplicaMessage.Data): DataMessage {
        val encoded = DataMessage.newBuilder()
            .setTransferId(data.transferId)
            .setViewId(data.viewId)
            .setRangeId(data.part.rangeId)
            .setAppliedIndex(data.part.appliedIndex)
            .setStart(data.start.toByteString())

        for ((key, value) in data.part.entries) {
            encoded.addEntries(DataEntry.newBuilder().setKey(key.toByteString()).setValue(value.toByteString()))
        }
        data.part.nextKey?.let { encoded.setNextKey(it.toByteString()) }
        data.part.firstMembers?.let { encoded.setFirstMembers(it.toRecord()) }
        data.part.viewEnd?.let { encoded.setDataEnd(it.toByteString()) }

        return encoded.build()
    }

    private fun decode(data: DataMessage): ReplicaMessage.Data {
        val entries = data.entriesList.map { Entry(it.key.toBytes(), it.value.toBytes()) }
        val nextKey = if (data.hasNextKey()) data.nextKey.toBytes() else null

        val firstMembers = if (data.hasFirstMembers()) GroupMembers.of(data.firstMembers) else null
        val viewEnd = if (data.hasDataEnd()) data.dataEnd.toBytes() else null
        val part = StatePart(data.rangeId, data.appliedIndex, entries, nextKey, firstMembers, viewEnd)

        return ReplicaMessage.Data(data.transferId, data.viewId, data.start.toBytes(), part)
    }
}
