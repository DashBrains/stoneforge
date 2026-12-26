package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.storage.AppliedState
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.ReceivedFile
import com.dashbrains.stoneforge.storage.copyAfterPowerLoss
import org.junit.jupiter.api.io.TempDir
import org.rocksdb.RocksDBException
import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries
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

            assertEquals(Bytes.ofUtf8("new"), AppliedState(database, KeyRange.ALL).get(key))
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
            assertFailsWith<IllegalStateException> { machine.runOperation(2, AppliedIndexQuery) }
            assertFailsWith<IllegalStateException> { machine.takeSnapshot(2) { } }
            assertFailsWith<IllegalStateException> { machine.installSnapshot(5, listOf(SnapshotContent.ReceivedData(7, fileName = null))) }

            assertEquals(1, failures.size)
        }
    }

    @Test
    fun `installs received data that is newer than the snapshot and skips the entries it holds`() {
        NodeDatabase.open(directory).use { database ->
            val machine = stateMachine(database)
            machine.runOperation(1, put("old"))
            writeReceivedFile(database, "7.sst", "from entry 7")

            machine.installSnapshot(5, listOf(SnapshotContent.ReceivedData(appliedIndex = 7, fileName = "7.sst")))
            machine.runOperation(6, put("from entry 6"))
            machine.runOperation(7, put("from entry 7"))

            assertEquals(Bytes.ofUtf8("from entry 7"), AppliedState(database, KeyRange.ALL).get(key))
            machine.runOperation(8, put("from entry 8"))
            assertEquals(Bytes.ofUtf8("from entry 8"), AppliedState(database, KeyRange.ALL).get(key))
            assertEquals(emptyList(), database.receivedDirectory.listDirectoryEntries())
        }
    }

    @Test
    fun `installed data survives a power loss, because its file is gone`() {
        val original = directory.resolve("original")
        val copy = directory.resolve("copy")
        val received = listOf(SnapshotContent.ReceivedData(appliedIndex = 7, fileName = "7.sst"))
        NodeDatabase.open(original).use { database ->
            writeReceivedFile(database, "7.sst", "from entry 7")
            stateMachine(database).installSnapshot(5, received)
            database.copyAfterPowerLoss(original, copy)
        }

        NodeDatabase.open(copy).use { database ->
            val machine = stateMachine(database)
            machine.installSnapshot(5, received)

            assertEquals(Bytes.ofUtf8("from entry 7"), AppliedState(database, KeyRange.ALL).get(key))
        }
    }

    @Test
    fun `installing the same snapshot again after a restart changes nothing`() {
        NodeDatabase.open(directory).use { database ->
            val received = SnapshotContent.ReceivedData(appliedIndex = 7, fileName = null)
            stateMachine(database).installSnapshot(5, listOf(received))
            stateMachine(database).runOperation(8, put("new"))

            stateMachine(database).installSnapshot(5, listOf(received))

            assertEquals(Bytes.ofUtf8("new"), AppliedState(database, KeyRange.ALL).get(key))
        }
    }

    @Test
    fun `refuses a snapshot that its data does not reach`() {
        NodeDatabase.open(directory).use { database ->
            val failures = mutableListOf<Throwable>()

            assertFailsWith<IllegalStateException> {
                stateMachine(database, failures::add).installSnapshot(5, listOf(SnapshotContent.AppliedData))
            }
            assertEquals(1, failures.size)
        }
    }

    private fun writeReceivedFile(database: NodeDatabase, name: String, value: String) {
        val file = ReceivedFile(database.receivedDirectory.resolve(name))
        file.append(listOf(Entry(key, Bytes.ofUtf8(value))))
        file.finish()
    }

    private fun stateMachine(database: NodeDatabase, onFailure: (Throwable) -> Unit = { throw it }) =
        ReplicatedStateMachine(AppliedState(database, KeyRange.ALL), database.receivedDirectory, onFailure)

    private fun put(value: String) = LogOperation.ApplyWrite(Write(listOf(Mutation.Put(key, Bytes.ofUtf8(value)))))
}
