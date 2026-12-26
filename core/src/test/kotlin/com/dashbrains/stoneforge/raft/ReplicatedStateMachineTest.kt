package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.storage.AppliedState
import com.dashbrains.stoneforge.storage.NodeDatabase
import org.junit.jupiter.api.io.TempDir
import org.rocksdb.RocksDBException
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ReplicatedStateMachineTest {

    @TempDir
    lateinit var directory: Path

    private val key = Bytes.ofUtf8("key")

    @Test
    fun `replaying the log after a restart does not apply entries again`() {
        NodeDatabase.open(directory).use { database ->
            val machine = stateMachine(database)
            machine.runOperation(1, put("old"))
            machine.runOperation(2, put("new"))
        }

        NodeDatabase.open(directory).use { database ->
            val machine = stateMachine(database)
            machine.runOperation(1, put("old"))

            assertEquals(Bytes.ofUtf8("new"), machine.runOperation(1, ReadOperation.Get(key)))
        }
    }

    @Test
    fun `refuses all work after a failed apply and reports it once`() {
        NodeDatabase.open(directory).use { database ->
            val failures = mutableListOf<Throwable>()
            val machine = stateMachine(database, failures::add)
            database.rocks.dropColumnFamily(database.metadata)

            assertFailsWith<RocksDBException> { machine.runOperation(1, put("value")) }
            assertFailsWith<IllegalStateException> { machine.runOperation(2, put("value")) }
            assertFailsWith<IllegalStateException> { machine.runOperation(2, ReadOperation.Get(key)) }

            assertEquals(1, failures.size)
        }
    }

    private fun stateMachine(database: NodeDatabase, onFailure: (Throwable) -> Unit = { throw it }) =
        ReplicatedStateMachine(AppliedState(database), onFailure)

    private fun put(value: String) = LogOperation.ApplyWrite(Write(listOf(Mutation.Put(key, Bytes.ofUtf8(value)))))
}
