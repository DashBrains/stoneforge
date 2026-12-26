package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.network.proto.CallFailedMessage
import com.dashbrains.stoneforge.network.proto.DataEntry
import com.dashbrains.stoneforge.network.proto.DataExpiredMessage
import com.dashbrains.stoneforge.network.proto.DataMessage
import com.dashbrains.stoneforge.network.proto.DataRequestMessage
import com.dashbrains.stoneforge.network.proto.PeerMessage
import com.dashbrains.stoneforge.network.proto.ReadIndexMessage
import com.dashbrains.stoneforge.network.proto.ReadIndexRequestMessage
import com.dashbrains.stoneforge.network.proto.WriteAnswerMessage
import com.dashbrains.stoneforge.network.proto.WriteRequestMessage
import com.dashbrains.stoneforge.raft.GROUP_ID
import com.dashbrains.stoneforge.raft.LogRecordCodec
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.raft.toByteString
import com.dashbrains.stoneforge.raft.toBytes
import com.dashbrains.stoneforge.storage.StatePart

/** Converts what replicas send each other to and from the messages on the network. */
internal object PeerMessageCodec {

    fun encode(from: String, to: String, message: ReplicaMessage): PeerMessage {
        val encoded = PeerMessage.newBuilder().setFrom(from).setTo(to)

        when (message) {
            is ReplicaMessage.Raft -> encoded.setRaft(RaftMessageCodec.encode(message.message))
            is ReplicaMessage.DataRequest -> encoded.setDataRequest(
                DataRequestMessage.newBuilder().setTransferId(message.transferId).setStart(message.start.toByteString()),
            )
            is ReplicaMessage.Data -> encoded.setData(encode(message))
            is ReplicaMessage.DataExpired -> encoded.setDataExpired(DataExpiredMessage.newBuilder().setTransferId(message.transferId))
            is ReplicaMessage.WriteRequest -> encoded.setWriteRequest(
                WriteRequestMessage.newBuilder().setCallId(message.callId).setWrite(LogRecordCodec.toRecord(message.write)),
            )
            is ReplicaMessage.WriteAnswer -> encoded.setWriteAnswer(encode(message))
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
    fun decode(message: PeerMessage): ReplicaMessage = when (message.contentCase) {
        PeerMessage.ContentCase.RAFT -> ReplicaMessage.Raft(RaftMessageCodec.decode(message.from, message.raft, if (message.rangeId == 0) GROUP_ID else message.rangeId))
        PeerMessage.ContentCase.DATA_REQUEST -> message.dataRequest.run { ReplicaMessage.DataRequest(transferId, start.toBytes()) }
        PeerMessage.ContentCase.DATA -> decode(message.data)
        PeerMessage.ContentCase.DATA_EXPIRED -> ReplicaMessage.DataExpired(message.dataExpired.transferId)
        PeerMessage.ContentCase.WRITE_REQUEST -> message.writeRequest.run { ReplicaMessage.WriteRequest(callId, LogRecordCodec.fromRecord(write)) }
        PeerMessage.ContentCase.WRITE_ANSWER -> decode(message.writeAnswer)
        PeerMessage.ContentCase.READ_INDEX_REQUEST -> ReplicaMessage.ReadIndexRequest(message.readIndexRequest.callId)
        PeerMessage.ContentCase.READ_INDEX -> message.readIndex.run { ReplicaMessage.ReadIndex(callId, index) }
        PeerMessage.ContentCase.CALL_FAILED -> message.callFailed.run { ReplicaMessage.CallFailed(callId, hadNoEffect) }
        PeerMessage.ContentCase.RANGE_BATCH, PeerMessage.ContentCase.CONTENT_NOT_SET, null ->
            throw IllegalArgumentException("unknown message from ${message.from}")
    }

    private fun encode(answer: ReplicaMessage.WriteAnswer): WriteAnswerMessage {
        val encoded = WriteAnswerMessage.newBuilder().setCallId(answer.callId)
        (answer.result as? WriteResult.ConditionFailed)?.let { encoded.setFailedCondition(it.key.toByteString()) }

        return encoded.build()
    }

    private fun decode(answer: WriteAnswerMessage): ReplicaMessage.WriteAnswer {
        val result = if (answer.hasFailedCondition()) WriteResult.ConditionFailed(answer.failedCondition.toBytes()) else WriteResult.Applied

        return ReplicaMessage.WriteAnswer(answer.callId, result)
    }

    private fun encode(data: ReplicaMessage.Data): DataMessage {
        val encoded = DataMessage.newBuilder()
            .setTransferId(data.transferId)
            .setAppliedIndex(data.appliedIndex)
            .setStart(data.start.toByteString())

        for ((key, value) in data.part.entries) {
            encoded.addEntries(DataEntry.newBuilder().setKey(key.toByteString()).setValue(value.toByteString()))
        }
        data.part.nextKey?.let { encoded.setNextKey(it.toByteString()) }

        return encoded.build()
    }

    private fun decode(data: DataMessage): ReplicaMessage.Data {
        val entries = data.entriesList.map { Entry(it.key.toBytes(), it.value.toBytes()) }
        val nextKey = if (data.hasNextKey()) data.nextKey.toBytes() else null

        return ReplicaMessage.Data(data.transferId, data.appliedIndex, data.start.toBytes(), StatePart(entries, nextKey))
    }
}
