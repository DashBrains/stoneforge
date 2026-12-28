package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Condition
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.ReceivedRange
import com.dashbrains.stoneforge.storage.copyAfterPowerLoss
import io.microraft.MembershipChangeMode
import io.microraft.model.impl.DefaultRaftModelFactory
import io.microraft.model.log.LogEntry
import io.microraft.model.log.SnapshotChunk
import io.microraft.persistence.RestoredRaftState
import org.junit.jupiter.api.io.TempDir
import org.rocksdb.WriteBatch
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RocksRaftStoreTest {

    @TempDir
    lateinit var directory: Path

    private val models = DefaultRaftModelFactory()
    private val nodes = listOf("n1", "n2", "n3").map(::NodeId)

    /** The members after a node was replaced. */
    private val later = GroupMembers(mapOf("n1" to null, "n2" to null, "n4" to InetSocketAddress.createUnresolved("n4.example", 7_000)), voting = setOf("n1", "n2"))
    private val key = Bytes.ofUtf8("key")
    private val value = Bytes.ofUtf8("value")
    private val database by lazy { NodeDatabase.open(directory.resolve("original")) }
    private val store by lazy { store(database) }

    @AfterTest
    fun close() = database.close()

    @Test
    fun `knows only its members before the first start`() {
        val restored = store.restore()

        assertEquals(nodes[0], restored.localEndpointPersistentState.localEndpoint)
        assertEquals(nodes.toSet(), restored.initialGroupMembers.votingMembers.toSet())
        assertEquals(0, restored.termPersistentState.term)
        assertEquals(null, restored.snapshotEntry)
        assertEquals(emptyList(), restored.logEntries)
    }

    @Test
    fun `refuses to change the node or its members`() {
        val other = models.createRaftEndpointPersistentStateBuilder().setLocalEndpoint(nodes[1]).setVoting(true).build()
        val members = models.createRaftGroupMembersViewBuilder().setLogIndex(0).setMembers(nodes.take(2)).setVotingMembers(nodes.take(2)).build()

        assertFailsWith<IOException> { store.persistAndFlushLocalEndpoint(other) }
        assertFailsWith<IOException> { store.persistAndFlushInitialGroupMembers(members) }
    }

    /** All of them use the same indexes and terms. */
    @Test
    fun `ranges keep their logs, terms and snapshots apart`() {
        val stores = listOf(1L, 2L, Long.MIN_VALUE).map { store(database, it) }
        for ((number, store) in stores.withIndex()) {
            store.persistAndFlushTerm(models.createRaftTermPersistentStateBuilder().setTerm(number + 1).setVotedFor(nodes[number]).build())
            store.persistLogEntries((1L..9L).map { entry(it, term = number + 1, LogOperation.NewTerm) })
        }

        stores[0].truncateLogEntriesFrom(5)
        stores[1].persistSnapshotChunk(snapshotChunk(index = 6, term = 2))
        stores[1].flush()
        stores[1].truncateLogEntriesUntil(6)

        val restored = afterPowerLoss { copy -> listOf(1L, 2L, Long.MIN_VALUE).map { store(copy, it).restore() } }
        assertEquals(listOf(1, 2, 3), restored.map { it.termPersistentState.term })
        assertEquals(listOf(null, 6L, null), restored.map { it.snapshotEntry?.index })
        assertEquals(listOf(1L..4L, 7L..9L, 1L..9L).map { it.toList() }, restored.map { state -> state.logEntries.map { it.index } })
        assertEquals(listOf(setOf(1), setOf(2), setOf(3)), restored.map { state -> state.logEntries.map { it.term }.toSet() })
    }

    @Test
    fun `a term and vote survive a power loss as soon as the call returns`() {
        store.persistAndFlushTerm(models.createRaftTermPersistentStateBuilder().setTerm(4).setVotedFor(nodes[1]).build())

        val term = restoreAfterPowerLoss().termPersistentState
        assertEquals(4, term.term)
        assertEquals(nodes[1], term.votedFor)
    }

    @Test
    fun `restores flushed entries exactly and drops unflushed ones`() {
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
        store.persistLogEntries((1L..5L).map { entry(it, term = 1, LogOperation.NewTerm) })

        store.truncateLogEntriesFrom(3)
        store.persistLogEntries(listOf(entry(3, term = 2, LogOperation.NewTerm)))
        store.flush()

        assertEquals(listOf(1, 1, 2), restoreAfterPowerLoss().logEntries.map { it.term })
    }

    /** A node tries a write again after a leader change, and can then log the same object a second time. */
    @Test
    fun `a write that enters the log again is stored with its new term`() {
        val write = LogOperation.ApplyWrite(Write(listOf(Mutation.Put(key, value))))
        store.persistLogEntries(listOf(entry(1, term = 1, write)))

        store.truncateLogEntriesFrom(1)
        store.persistLogEntries(listOf(entry(1, term = 2, write)))
        store.flush()

        assertEquals(listOf(2), restoreAfterPowerLoss().logEntries.map { it.term })
        assertEquals(2, LogRecordCodec.decode(LogRecordCodec.encode(2, write)).term)
    }

    @Test
    fun `refuses to restore a log with a gap`() {
        store.persistLogEntries(listOf(entry(1, term = 1, LogOperation.NewTerm), entry(3, term = 1, LogOperation.NewTerm)))

        assertFailsWith<IllegalStateException> { store.restore() }
    }

    @Test
    fun `restores the newest snapshot and the entries after it`() {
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
        store.persistLogEntries((1L..4L).map { entry(it, term = 1, LogOperation.NewTerm) })
        takeSnapshot(index = 4, term = 1)
        store.flush()

        store.persistSnapshotChunk(snapshotChunk(index = 8, term = 1))

        assertEquals(4, restoreAfterPowerLoss().snapshotEntry?.index)
    }

    @Test
    fun `drops entries that a snapshot from a newer leader contradicts`() {
        store.persistLogEntries((1L..9L).map { entry(it, term = 1, LogOperation.NewTerm) })
        store.persistSnapshotChunk(snapshotChunk(index = 5, term = 3))
        store.flush()

        assertEquals(emptyList(), store.restore().logEntries)

        // The dropped entries must not come back once the log grows past them again.
        store.persistLogEntries(listOf(entry(6, term = 3, LogOperation.NewTerm)))
        store.flush()
        assertEquals(listOf(6L), restoreAfterPowerLoss().logEntries.map { it.index })
    }

    @Test
    fun `continues after a snapshot that the log never reached`() {
        store.persistLogEntries((1L..4L).map { entry(it, term = 1, LogOperation.NewTerm) })
        store.persistSnapshotChunk(snapshotChunk(index = 8, term = 3))
        store.flush()

        assertEquals(emptyList(), store.restore().logEntries)
        store.persistLogEntries(listOf(entry(9, term = 3, LogOperation.NewTerm)))
        store.flush()

        assertEquals(listOf(9L), restoreAfterPowerLoss().logEntries.map { it.index })
    }

    @Test
    fun `restores where received data waits`() {
        val following = listOf(ReceivedRange(-5, key, 1, "upper.sst", later), ReceivedRange(-6, value, 0, fileName = null, firstMembers = null))
        val received = listOf(SnapshotContent.ReceivedData(9, "data.sst"), SnapshotContent.ReceivedData(12, fileName = null, following))
        received.forEachIndexed { position, content ->
            store.persistSnapshotChunk(snapshotChunk(index = 8L + position, term = 1, content))
            store.flush()

            val chunks = checkNotNull(store.restore().snapshotEntry).operation as List<*>
            val restored = (chunks.single() as SnapshotChunk).operation as SnapshotContent.ReceivedData
            assertEquals(content, restored)
            assertEquals(content.following.map { it.firstMembers?.addresses }, restored.following.map { it.firstMembers?.addresses })
        }
    }

    /** Every node has to start a new range the same way, or they would disagree about the first entries of its log. */
    @Test
    fun `a new range starts with a snapshot of the split and continues after it`() {
        val upper = KeyRange(id = -5, key, end = null)
        putFirstState(upper, later, hasData = true)
        val newStore = store(database, upper.id)
        newStore.persistLogEntries(listOf(entry(2, term = 1, LogOperation.NewTerm)))
        newStore.flush()

        val restored = afterPowerLoss { store(it, upper.id).restore() }
        assertEquals(1, restored.termPersistentState.term)
        assertEquals(null, restored.termPersistentState.votedFor)
        val snapshot = checkNotNull(restored.snapshotEntry)
        assertEquals(1L to 1, snapshot.index to snapshot.term)
        assertEquals(listOf(2L), restored.logEntries.map { it.index })
        for (view in listOf(snapshot.groupMembersView, restored.initialGroupMembers)) {
            assertEquals(later.voting, view.votingMembers.map { it.nodeId }.toSet())
            assertEquals(later.addresses, view.toGroupMembers().addresses)
        }
    }

    /** It must not claim that it holds the state after the split, because the leader would then send only later entries. */
    @Test
    fun `a new range without data starts with an empty log and its members`() {
        val upper = KeyRange(id = -5, key, end = null)
        putFirstState(upper, later, hasData = false)

        val restored = afterPowerLoss { store(it, upper.id).restore() }

        assertEquals(null, restored.snapshotEntry)
        assertEquals(0, restored.termPersistentState.term)
        assertEquals(later.addresses, restored.initialGroupMembers.toGroupMembers().addresses)
    }

    @Test
    fun `a new range without first members belongs to the nodes that created the cluster`() {
        val upper = KeyRange(id = -5, key, end = null)
        putFirstState(upper, members = null, hasData = true)

        val restored = afterPowerLoss { store(it, upper.id).restore() }

        assertEquals(nodes.toSet(), restored.initialGroupMembers.votingMembers.toSet())
        assertEquals(nodes.toSet(), checkNotNull(restored.snapshotEntry).groupMembersView.votingMembers.toSet())
    }

    /** MicroRaft would let a learner start elections if this were wrong, and would keep a voter from them. */
    @Test
    fun `whether the node votes follows from the newest members it has stored`() {
        val withLearner = GroupMembers(all = setOf("n1", "n2", "n3"), voting = setOf("n2", "n3"))
        val joined = GroupMembers(all = setOf("n1", "n2", "n3"), voting = setOf("n1", "n2", "n3"))
        val promotion = LogOperation.MembersChange(joined, "n1", MembershipChangeMode.ADD_OR_PROMOTE_TO_FOLLOWER)
        assertTrue(store.restore().localEndpointPersistentState.isVoting)

        store.persistSnapshotChunk(snapshotChunk(index = 5, term = 1, members = withLearner.toView(logIndex = 3)))
        store.flush()
        assertFalse(restoreAfterPowerLoss().localEndpointPersistentState.isVoting)

        store.persistLogEntries(listOf(entry(6, term = 1, promotion), entry(7, term = 1, LogOperation.NewTerm)))
        store.flush()
        assertTrue(store.restore().localEndpointPersistentState.isVoting)

        store.truncateLogEntriesFrom(6)
        store.flush()
        assertFalse(store.restore().localEndpointPersistentState.isVoting)
    }

    private fun putFirstState(range: KeyRange, members: GroupMembers?, hasData: Boolean) = WriteBatch().use { batch ->
        store.putFirstState(batch, range, members, hasData)
        database.write(batch)
        store.flush()
    }

    private fun takeSnapshot(index: Long, term: Int, truncateUntil: Long = index) {
        store.persistSnapshotChunk(snapshotChunk(index, term))
        store.flush()
        store.truncateLogEntriesUntil(truncateUntil)
    }

    private fun restoreAfterPowerLoss(): RestoredRaftState = afterPowerLoss { store(it).restore() }

    private fun <T> afterPowerLoss(read: (NodeDatabase) -> T): T {
        val copy = directory.resolve("copy")
        database.copyAfterPowerLoss(directory.resolve("original"), copy)

        return NodeDatabase.open(copy).use(read)
    }

    private fun store(database: NodeDatabase, rangeId: Long = 1) =
        RocksRaftStore(database, KeyRange(rangeId, Bytes.EMPTY, end = null), "n1", setOf("n1", "n2", "n3"))

    private fun entry(index: Long, term: Int, operation: LogOperation): LogEntry =
        models.createLogEntryBuilder().setIndex(index).setTerm(term).setOperation(operation).build()
}
