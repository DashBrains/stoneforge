package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Condition
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.raft.proto.ConditionRecord
import com.dashbrains.stoneforge.raft.proto.LogRecord
import com.dashbrains.stoneforge.raft.proto.MutationRecord
import com.dashbrains.stoneforge.raft.proto.NewTermRecord
import com.dashbrains.stoneforge.raft.proto.WriteRecord
import com.google.protobuf.ByteString

/** Converts log entries to and from the records that nodes store and send. */
internal object LogRecordCodec {

    fun encode(term: Int, operation: LogOperation): ByteArray = toRecord(term, operation).toByteArray()

    fun toRecord(term: Int, operation: LogOperation): LogRecord {
        val record = LogRecord.newBuilder().setTerm(term)

        when (operation) {
            is LogOperation.ApplyWrite -> record.setWrite(operation.write.toRecord())
            LogOperation.NewTerm -> record.setNewTerm(NewTermRecord.getDefaultInstance())
        }

        return record.build()
    }

    fun decode(bytes: ByteArray): DecodedLogRecord = fromRecord(LogRecord.parseFrom(bytes))

    fun fromRecord(record: LogRecord): DecodedLogRecord {
        val operation = when (record.operationCase) {
            LogRecord.OperationCase.WRITE -> LogOperation.ApplyWrite(record.write.toWrite())
            LogRecord.OperationCase.NEW_TERM -> LogOperation.NewTerm
            LogRecord.OperationCase.OPERATION_NOT_SET, null -> error("log record has no operation this version knows")
        }

        return DecodedLogRecord(record.term, operation)
    }

    private fun Write.toRecord(): WriteRecord = WriteRecord.newBuilder()
        .addAllConditions(conditions.map { it.toRecord() })
        .addAllMutations(mutations.map { it.toRecord() })
        .build()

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

    private fun WriteRecord.toWrite() = Write(
        mutations = mutationsList.map { record ->
            val key = record.key.toBytes()
            if (record.hasValue()) Mutation.Put(key, record.value.toBytes()) else Mutation.Delete(key)
        },
        conditions = conditionsList.map { record ->
            Condition(record.key.toBytes(), if (record.hasExpectedValue()) record.expectedValue.toBytes() else null)
        },
    )
}

internal fun Bytes.toByteString(): ByteString = ByteString.copyFrom(toByteArray())

internal fun ByteString.toBytes(): Bytes = Bytes.of(toByteArray())

internal data class DecodedLogRecord(val term: Int, val operation: LogOperation)
