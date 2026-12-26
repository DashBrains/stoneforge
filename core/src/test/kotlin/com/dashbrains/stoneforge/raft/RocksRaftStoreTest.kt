package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Condition
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.copyAfterPowerLoss
import io.microraft.model.impl.DefaultRaftModelFactory
import io.microraft.model.log.LogEntry
import io.microraft.model.log.SnapshotChunk
import io.microraft.persistence.RestoredRaftState
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class RocksRaftStoreTest {

    @TempDir
    lateinit var directory: Path

    private val models = DefaultRaftModelFactory()
    private val nodes = listOf("n1", "n2", "n3").map(::NodeId)
    private val key = Bytes.ofUtf8("key")
    private val value = Bytes.ofUtf8("value")
    private val database by lazy { NodeDatabase.open(directory.resolve("original")) }
    private val store by lazy { RocksRaftStore(database) }

    @AfterTest
    fun close() = database.close()

    @Test
    fun `has nothing to restore before the first start finishes`() {
        assertNull(store.restore())

        store.persistAndFlushLocalEndpoint(
            models.createRaftEndpointPersistentStateBuilder().setLocalEndpoint(nodes[0]).setVoting(true).build(),
        )
        assertNull(store.restore())
    }

    @Test
    fun `a term and vote survive a power loss as soon as the call returns`() {
        persistIdentity()

        store.persistAndFlushTerm(models.createRaftTermPersistentStateBuilder().setTerm(4).setVotedFor(nodes[1]).build())

        val term = restoreAfterPowerLoss().termPersistentState
        assertEquals(4, term.term)
        assertEquals(nodes[1], term.votedFor)
    }

    @Test
    fun `identity and members survive a power loss as soon as the call returns`() {
        persistIdentity()

        val restored = restoreAfterPowerLoss()
        assertEquals(nodes[0], restored.localEndpointPersistentState.localEndpoint)
        assertEquals(nodes.toSet(), restored.initialGroupMembers.votingMembers.toSet())
        assertEquals(0, restored.termPersistentState.term)
    }

    @Test
    fun `restores flushed entries exactly and drops unflushed ones`() {
        persistIdentity()
        val operations = listOf(
            LogOperation.NewTerm,
            LogOperation.ApplyWrite(Write(listOf(Mutation.Put(key, value), Mutation.Delete(value)))),
            LogOperation.ApplyWrite(Write(listOf(Mutation.Put(key, Bytes.EMPTY)), listOf(Condition(key, null)))),
            LogOperation.ApplyWrite(Write(listOf(Mutation.Delete(key)), listOf(Condition(key, Bytes.EMPTY)))),
        )
        store.persistLogEntries(operations.mapIndexed { position, operation -> entry(position + 1L, term = 2, operation) })
        store.flush()

        store.persistLogEntries(listOf(entry(5, term = 2, LogOperation.NewTerm)))

        val restored = restoreAfterPowerLoss().logEntries
        assertEquals(operations, restored.map { it.operation })
        assertEquals(listOf(1L, 2L, 3L, 4L), restored.map { it.index })
        assertEquals(setOf(2), restored.map { it.term }.toSet())
    }

    @Test
    fun `replaces entries that a new leader overwrites`() {
        persistIdentity()
        store.persistLogEntries((1L..5L).map { entry(it, term = 1, LogOperation.NewTerm) })

        store.truncateLogEntriesFrom(3)
        store.persistLogEntries(listOf(entry(3, term = 2, LogOperation.NewTerm)))
        store.flush()

        assertEquals(listOf(1, 1, 2), restoreAfterPowerLoss().logEntries.map { it.term })
    }

    @Test
    fun `refuses to restore a log with a gap`() {
        persistIdentity()
        store.persistLogEntries(listOf(entry(1, term = 1, LogOperation.NewTerm), entry(3, term = 1, LogOperation.NewTerm)))

        assertFailsWith<IllegalStateException> { store.restore() }
    }

    @Test
    fun `restores the newest snapshot and the entries after it`() {
        persistIdentity()
        store.persistLogEntries((1L..9L).map { entry(it, term = 1, LogOperation.NewTerm) })
        takeSnapshot(index = 4, term = 1)
        takeSnapshot(index = 8, term = 1, truncateUntil = 6)
        store.flush()

        val restored = restoreAfterPowerLoss()
        assertEquals(8, restored.snapshotEntry?.index)
        assertEquals(1, restored.snapshotEntry?.term)
        assertEquals(nodes.toSet(), restored.snapshotEntry?.groupMembersView?.votingMembers?.toSet())
        assertEquals(listOf(9L), restored.logEntries.map { it.index })
    }

    @Test
    fun `keeps the older snapshot until the newer one is flushed`() {
        persistIdentity()
        store.persistLogEntries((1L..4L).map { entry(it, term = 1, LogOperation.NewTerm) })
        takeSnapshot(index = 4, term = 1)
        store.flush()

        store.persistSnapshotChunk(snapshotChunk(index = 8, term = 1))

        assertEquals(4, restoreAfterPowerLoss().snapshotEntry?.index)
    }

    @Test
    fun `drops entries that a snapshot from a newer leader contradicts`() {
        persistIdentity()
        store.persistLogEntries((1L..9L).map { entry(it, term = 1, LogOperation.NewTerm) })
        store.persistSnapshotChunk(snapshotChunk(index = 5, term = 3))
        store.flush()

        assertEquals(emptyList(), checkNotNull(store.restore()).logEntries)

        // The dropped entries must not come back once the log grows past them again.
        store.persistLogEntries(listOf(entry(6, term = 3, LogOperation.NewTerm)))
        store.flush()
        assertEquals(listOf(6L), restoreAfterPowerLoss().logEntries.map { it.index })
    }

    @Test
    fun `continues after a snapshot that the log never reached`() {
        persistIdentity()
        store.persistLogEntries((1L..4L).map { entry(it, term = 1, LogOperation.NewTerm) })
        store.persistSnapshotChunk(snapshotChunk(index = 8, term = 3))
        store.flush()

        assertEquals(emptyList(), checkNotNull(store.restore()).logEntries)
        store.persistLogEntries(listOf(entry(9, term = 3, LogOperation.NewTerm)))
        store.flush()

        assertEquals(listOf(9L), restoreAfterPowerLoss().logEntries.map { it.index })
    }

    @Test
    fun `restores where received data waits`() {
        persistIdentity()
        val received = listOf(SnapshotContent.ReceivedData(9, "data.sst"), SnapshotContent.ReceivedData(12, fileName = null))
        received.forEachIndexed { position, content ->
            store.persistSnapshotChunk(snapshotChunk(index = 8L + position, term = 1, content))
            store.flush()

            val chunks = checkNotNull(checkNotNull(store.restore()).snapshotEntry).operation as List<*>
            assertEquals(content, (chunks.single() as SnapshotChunk).operation)
        }
    }

    private fun takeSnapshot(index: Long, term: Int, truncateUntil: Long = index) {
        store.persistSnapshotChunk(snapshotChunk(index, term))
        store.flush()
        store.truncateLogEntriesUntil(truncateUntil)
    }

    private fun persistIdentity() {
        store.persistAndFlushLocalEndpoint(
            models.createRaftEndpointPersistentStateBuilder().setLocalEndpoint(nodes[0]).setVoting(true).build(),
        )
        store.persistAndFlushInitialGroupMembers(testMembers)
    }

    private fun restoreAfterPowerLoss(): RestoredRaftState {
        val copy = directory.resolve("copy")
        database.copyAfterPowerLoss(directory.resolve("original"), copy)

        return NodeDatabase.open(copy).use { checkNotNull(RocksRaftStore(it).restore()) }
    }

    private fun entry(index: Long, term: Int, operation: LogOperation): LogEntry =
        models.createLogEntryBuilder().setIndex(index).setTerm(term).setOperation(operation).build()
}
