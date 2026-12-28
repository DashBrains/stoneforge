package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Condition
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.raft.proto.ConditionRecord
import com.dashbrains.stoneforge.raft.proto.LogRecord
import com.dashbrains.stoneforge.raft.proto.MembersChangeRecord
import com.dashbrains.stoneforge.raft.proto.MutationRecord
import com.dashbrains.stoneforge.raft.proto.NewTermRecord
import com.dashbrains.stoneforge.raft.proto.SplitRecord
import com.dashbrains.stoneforge.raft.proto.WriteRecord
import com.dashbrains.stoneforge.storage.GroupMembers
import com.google.protobuf.ByteString
import com.google.protobuf.UnsafeByteOperations
import io.microraft.MembershipChangeMode

/** Converts log entries to and from the records that nodes store and send. */
internal object LogRecordCodec {

    /** Returns the bytes of a record. Nobody may change them, because the disk and the messages to other nodes share them. */
    fun encode(term: Int, operation: LogOperation): ByteArray =
        (operation as? LogOperation.ApplyWrite)?.record?.takeIf { it.term == term }?.bytes ?: toRecord(term, operation).toByteArray()

    /** Like [encode], and keeps the bytes for the messages that carry the entry next. */
    fun encodeAndKeep(term: Int, operation: LogOperation): ByteArray =
        encode(term, operation).also {
            if (operation is LogOperation.ApplyWrite && operation.record?.term != term) operation.record = EncodedRecord(term, it)
        }

    /** Decodes an entry that another node sent and keeps the bytes, because this node stores the same ones. */
    fun decodeAndKeep(bytes: ByteArray): DecodedLogRecord =
        decode(bytes).also { if (it.operation is LogOperation.ApplyWrite) it.operation.record = EncodedRecord(it.term, bytes) }

    private fun toRecord(term: Int, operation: LogOperation): LogRecord {
        val record = LogRecord.newBuilder().setTerm(term)

        when (operation) {
            is LogOperation.ApplyWrite -> record.setWrite(toRecord(operation.write))
            is LogOperation.Split -> record.setSplit(toRecord(operation))
            is LogOperation.MembersChange -> record.setMembersChange(toRecord(operation))
            LogOperation.NewTerm -> record.setNewTerm(NewTermRecord.getDefaultInstance())
        }

        return record.build()
    }

    fun decode(bytes: ByteArray): DecodedLogRecord = fromRecord(LogRecord.parseFrom(bytes))

    private fun fromRecord(record: LogRecord): DecodedLogRecord {
        val operation = when (record.operationCase) {
            LogRecord.OperationCase.WRITE -> LogOperation.ApplyWrite(fromRecord(record.write))
            LogRecord.OperationCase.SPLIT -> fromRecord(record.split)
            LogRecord.OperationCase.MEMBERS_CHANGE -> fromRecord(record.membersChange)
            LogRecord.OperationCase.NEW_TERM -> LogOperation.NewTerm
            LogRecord.OperationCase.OPERATION_NOT_SET, null -> error("log record has no operation this version knows")
        }

        return DecodedLogRecord(record.term, operation)
    }

    fun toRecord(write: Write): WriteRecord = WriteRecord.newBuilder()
        .addAllConditions(write.conditions.map { it.toRecord() })
        .addAllMutations(write.mutations.map { it.toRecord() })
        .build()

    fun toRecord(split: LogOperation.Split): SplitRecord =
        SplitRecord.newBuilder().setKey(split.key.toByteString()).setNewRangeId(split.newRangeId).build()

    fun fromRecord(split: SplitRecord) = LogOperation.Split(split.key.toBytes(), split.newRangeId)

    private fun toRecord(change: LogOperation.MembersChange): MembersChangeRecord = MembersChangeRecord.newBuilder()
        .setMembers(change.result.toRecord())
        .setNodeId(change.replica.nodeId)
        .setNumber(change.replica.number)
        .setKind(
            when (change.kind) {
                MembershipChangeMode.ADD_LEARNER -> MembersChangeRecord.Kind.ADD_LEARNER
                MembershipChangeMode.ADD_OR_PROMOTE_TO_FOLLOWER -> MembersChangeRecord.Kind.PROMOTE
                MembershipChangeMode.REMOVE_MEMBER -> MembersChangeRecord.Kind.REMOVE
            },
        )
        .build()

    private fun fromRecord(change: MembersChangeRecord): LogOperation.MembersChange {
        val kind = when (change.kind) {
            MembersChangeRecord.Kind.ADD_LEARNER -> MembershipChangeMode.ADD_LEARNER
            MembersChangeRecord.Kind.PROMOTE -> MembershipChangeMode.ADD_OR_PROMOTE_TO_FOLLOWER
            MembersChangeRecord.Kind.REMOVE -> MembershipChangeMode.REMOVE_MEMBER
            else -> error("log record has a change of the members that this version does not know")
        }

        return LogOperation.MembersChange(GroupMembers.of(change.members), ReplicaId(change.nodeId, change.number), kind)
    }

    private fun Condition.toRecord(): ConditionRecord {
        val record = ConditionRecord.newBuilder().setKey(key.toByteString())
        expectedValue?.let { record.setExpectedValue(it.toByteString()) }

        return record.build()
    }

    private fun Mutation.toRecord(): MutationRecord {
        val record = MutationRecord.newBuilder().setKey(key.toByteString())
        if (this is Mutation.Put) record.setValue(value.toByteString())

        return record.build()
    }

    fun fromRecord(write: WriteRecord) = Write(
        mutations = write.mutationsList.map { record ->
            val key = record.key.toBytes()
            if (record.hasValue()) Mutation.Put(key, record.value.toBytes()) else Mutation.Delete(key)
        },
        conditions = write.conditionsList.map { record ->
            Condition(record.key.toBytes(), if (record.hasExpectedValue()) record.expectedValue.toBytes() else null)
        },
    )
}

internal fun Bytes.toByteString(): ByteString = UnsafeByteOperations.unsafeWrap(shared)

internal fun ByteString.toBytes(): Bytes = Bytes.owning(toByteArray())

/** The bytes of a log record with its [term]. The same write can enter the log again in a later one. */
internal class EncodedRecord(val term: Int, val bytes: ByteArray)

internal data class DecodedLogRecord(val term: Int, val operation: LogOperation)
