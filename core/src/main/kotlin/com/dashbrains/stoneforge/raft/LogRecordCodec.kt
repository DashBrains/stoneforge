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

/** Converts log entries to and from the bytes stored on disk. */
internal object LogRecordCodec {

    fun encode(term: Int, operation: LogOperation): ByteArray {
        val record = LogRecord.newBuilder().setTerm(term)

        when (operation) {
            is LogOperation.ApplyWrite -> record.setWrite(operation.write.toRecord())
            LogOperation.NewTerm -> record.setNewTerm(NewTermRecord.getDefaultInstance())
        }

        return record.build().toByteArray()
    }

    fun decode(bytes: ByteArray): DecodedLogRecord {
        val record = LogRecord.parseFrom(bytes)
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

    private fun Bytes.toByteString(): ByteString = ByteString.copyFrom(toByteArray())

    private fun ByteString.toBytes(): Bytes = Bytes.of(toByteArray())
}

internal data class DecodedLogRecord(val term: Int, val operation: LogOperation)
