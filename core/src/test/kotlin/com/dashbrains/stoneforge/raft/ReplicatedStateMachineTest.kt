package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Condition
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.storage.AppliedState
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.NodeIdentity
import com.dashbrains.stoneforge.storage.RangeList
import com.dashbrains.stoneforge.storage.ReceivedFile
import com.dashbrains.stoneforge.storage.copyAfterPowerLoss
import org.junit.jupiter.api.io.TempDir
import org.rocksdb.WriteBatch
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
    private val members = GroupMembers.first(setOf("n1"), voting = setOf("n1"))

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

    /** The log keeps applied entries in memory until the next snapshot. */
    @Test
    fun `an applied write no longer keeps its encoded form`() {
        NodeDatabase.open(directory).use { database ->
            val machine = stateMachine(database)
            val writes = List(2) { put("value").also { LogRecordCodec.encodeAndKeep(term = 1, it) } }
            assertEquals(true, writes.all { it.record != null })

            machine.runOperation(2, writes[0])
            machine.runOperation(1, writes[1])

            assertEquals(listOf(null, null), writes.map { it.record })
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

    @Test
    fun `a change has no effect if an earlier split moved one of its keys`() {
        NodeDatabase.open(directory).use { database ->
            NodeIdentity("n1", setOf("n1"), splitKeys = emptyList()).claim(database)
            val machine = stateMachine(database)
            assertEquals(ChangeResult.Done(WriteResult.Applied), machine.runOperation(1, put("value")))
            assertEquals(ChangeResult.Done(WriteResult.Applied), machine.runOperation(2, LogOperation.Split(key, newRangeId = 9)))

            val lower = Bytes.ofUtf8("a")
            val both = Write(listOf(Mutation.Put(lower, lower)), listOf(Condition(key, Bytes.ofUtf8("value"))))
            assertEquals(ChangeResult.KeysMoved, machine.runOperation(3, put("late")))
            assertEquals(ChangeResult.KeysMoved, machine.runOperation(4, LogOperation.ApplyWrite(both)))
            assertEquals(ChangeResult.KeysMoved, machine.runOperation(5, LogOperation.Split(key, newRangeId = 10)))
            assertEquals(ChangeResult.Done(WriteResult.Applied), machine.runOperation(6, LogOperation.Split(Bytes.EMPTY, newRangeId = 11)))

            val (first, second) = RangeList.read(database).map { AppliedState(database, it.range) }
            assertEquals(listOf(1L, 9L), listOf(first, second).map { it.range.id })
            assertEquals(6, first.appliedIndex)
            assertEquals(null, first.get(lower))
            assertEquals(Bytes.ofUtf8("value"), second.get(key))
        }
    }

    private fun writeReceivedFile(database: NodeDatabase, name: String, value: String) {
        val file = ReceivedFile(database.receivedDirectory.resolve(name))
        file.append(listOf(Entry(key, Bytes.ofUtf8(value))))
        file.finish()
    }

    private fun stateMachine(database: NodeDatabase, onFailure: (Throwable) -> Unit = { throw it }) =
        ReplicatedStateMachine(AppliedState(database, KeyRange.ALL), database.receivedDirectory, newRanges, onFailure) { members }

    private val newRanges = object : NewRanges {
        override fun isMember(newRangeId: Long, members: GroupMembers?) = true

        override fun putFirstState(batch: WriteBatch, newRange: KeyRange, members: GroupMembers?) = Unit
    }

    private fun put(value: String) = LogOperation.ApplyWrite(Write(listOf(Mutation.Put(key, Bytes.ofUtf8(value)))))
}
