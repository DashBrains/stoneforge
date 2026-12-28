package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.raft.proto.SnapshotRecord
import com.dashbrains.stoneforge.raft.proto.TermRecord
import com.dashbrains.stoneforge.storage.FIRST_SPLIT_INDEX
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.RemovedReplicas
import com.dashbrains.stoneforge.storage.startsWith
import io.microraft.model.impl.DefaultRaftModelFactory
import io.microraft.model.log.LogEntry
import io.microraft.model.log.RaftGroupMembersView
import io.microraft.model.log.SnapshotChunk
import io.microraft.model.log.SnapshotEntry
import io.microraft.model.persistence.RaftEndpointPersistentState
import io.microraft.model.persistence.RaftTermPersistentState
import io.microraft.persistence.RaftStore
import io.microraft.persistence.RestoredRaftState
import org.rocksdb.ReadOptions
import org.rocksdb.WriteBatch
import java.io.IOException
import java.nio.ByteBuffer

private val TERM_NAME = "raft_term".encodeToByteArray()
private val SNAPSHOT_NAME = "raft_snapshot/".encodeToByteArray()

/** The term of the entry up to which the data of a range that a split created counts. It is the same on every node. */
private const val FIRST_SPLIT_TERM = 1

/** What a node stores about the ranges that splits cut off its own ones. */
internal interface NewRanges {

    /** Whether this node gets a replica of the range [newRangeId], which starts with these [members]. */
    fun isMember(newRangeId: Long, members: GroupMembers?): Boolean

    /** Adds to a batch what the Raft group of the [newRange] starts with. */
    fun putFirstState(batch: WriteBatch, newRange: KeyRange, members: GroupMembers?)
}

/** Keeps MicroRaft's log, term, vote and snapshot markers of one [range] in the node's database. */
internal class RocksRaftStore(
    private val database: NodeDatabase,
    private val range: KeyRange,
    private val replica: ReplicaId,
    /** The founders assigned to this range. */
    private val founders: Set<String>,
) : RaftStore, NewRanges {

    private val models = DefaultRaftModelFactory()
    private val termKey = termKeyOf(range)
    private val snapshotPrefix = snapshotPrefixOf(range)

    private val foundingMembers get() = GroupMembers.first(founders)

    /** Who kept the range before the first entry of its log. */
    private val firstMembers = ReadOptions().use { GroupMembers.readFirst(database, range, it) } ?: foundingMembers

    /**
     * Stores nothing. Whether the node votes follows from the members in the log and the snapshot. MicroRaft
     * sets its flag after it has stored those, so a crash in between would leave a record that contradicts them.
     */
    override fun persistAndFlushLocalEndpoint(state: RaftEndpointPersistentState) {
        if (state.localEndpoint != replica) throw IOException("the identity of a replica cannot change")
    }

    override fun persistAndFlushInitialGroupMembers(members: RaftGroupMembersView) {
        if (members.toGroupMembers() != firstMembers) throw IOException("the first members of a range cannot change")
    }

    override fun persistAndFlushTerm(state: RaftTermPersistentState) {
        val record = TermRecord.newBuilder().setTerm(state.term)
        state.votedFor?.let { record.setVotedFor(it.nodeId).setVotedForNumber(it.asReplica.number) }
        write { batch -> batch.put(database.metadata, termKey, record.build().toByteArray()) }
        flush()
    }

    override fun persistLogEntries(entries: List<LogEntry>) = write { batch ->
        entries.forEach { entry ->
            val operation = entry.operation as? LogOperation
                ?: throw IOException("cannot store a ${entry.operation.javaClass.name} in the log")
            batch.put(database.raftLog, logKey(entry.index), LogRecordCodec.encodeAndKeep(entry.term, operation))
        }
    }

    override fun truncateLogEntriesFrom(logIndexInclusive: Long) = write { batch ->
        batch.deleteRange(database.raftLog, logKey(logIndexInclusive), logKey(Long.MAX_VALUE))
    }

    /** Also deletes every snapshot but the newest. MicroRaft calls this only once the newest is durable. */
    override fun truncateLogEntriesUntil(logIndexInclusive: Long) = write { batch ->
        batch.deleteRange(database.raftLog, logKey(0), logKey(logIndexInclusive + 1))
        snapshotIndexes().dropLast(1).forEach { batch.delete(database.metadata, snapshotKey(it)) }
    }

    /** The next [flush] also covers all applied data, so the log before the snapshot is no longer needed. */
    override fun persistSnapshotChunk(chunk: SnapshotChunk) {
        if (chunk.snapshotChunkCount != 1) throw IOException("a snapshot has one chunk, got ${chunk.snapshotChunkCount}")

        val record = SnapshotRecord.newBuilder()
            .setTerm(chunk.term)
            .setMembers(chunk.groupMembersView.toRecord())
            .setMembersIndex(chunk.groupMembersView.logIndex)
        when (val content = chunk.operation as? SnapshotContent) {
            SnapshotContent.AppliedData -> {}
            is SnapshotContent.ReceivedData -> record.setReceived(ReceivedDataCodec.encode(content))
            null -> throw IOException("cannot store a ${chunk.operation.javaClass.name} as a snapshot")
        }

        write { batch -> batch.put(database.metadata, snapshotKey(chunk.index), record.build().toByteArray()) }
    }

    override fun deleteSnapshotChunks(logIndex: Long, snapshotChunkCount: Int) = write { batch ->
        batch.delete(database.metadata, snapshotKey(logIndex))
    }

    override fun flush() = wrapFailure { database.sync() }

    /**
     * A range that a split creates starts with replicas that have the number 0. If this node had that one before and deleted
     * it, only a later change of the members can bring the range back, with a higher number.
     */
    override fun isMember(newRangeId: Long, members: GroupMembers?): Boolean =
        ReplicaId(replica.nodeId, 0) in (members ?: foundingMembers).all && RemovedReplicas.highestNumber(database, newRangeId) == null

    /**
     * The [members] are those of the range that was cut, as of the split. They are `null` if another node sent
     * the range and split it before nodes could be replaced, when only the founders kept ranges.
     */
    override fun putFirstState(batch: WriteBatch, newRange: KeyRange, members: GroupMembers?) =
        putFirstRaftState(batch, database, newRange, members ?: foundingMembers)

    /** Adds the deletion of everything that this class has stored to [batch]. MicroRaft must have stopped. */
    fun delete(batch: WriteBatch) {
        // Numbers count as unsigned in the order of the keys, so -1 comes after every index.
        batch.deleteRange(database.raftLog, logKey(0), logKey(-1))
        batch.deleteRange(database.metadata, snapshotKey(0), snapshotKey(-1))
        batch.delete(database.metadata, termKey)
    }

    /** Returns what this node knew about the range before it stopped. Before the first start, that is only the members. */
    fun restore(): RestoredRaftState {
        // The term is first stored when the node joins or starts an election.
        val term = metadata(termKey)?.let(TermRecord::parseFrom) ?: TermRecord.getDefaultInstance()
        val snapshot = readSnapshot()
        val entries = entriesAfter(snapshot)
        val newestMembers = entries.map { it.operation }.filterIsInstance<LogOperation.MembersChange>().lastOrNull()?.result
            ?: snapshot?.groupMembersView?.toGroupMembers()
            ?: firstMembers

        return RestoredRaftState(
            models.createRaftEndpointPersistentStateBuilder()
                .setLocalEndpoint(replica)
                .setVoting(replica in newestMembers.voting)
                .build(),
            firstMembers.toView(logIndex = 0),
            models.createRaftTermPersistentStateBuilder()
                .setTerm(term.term)
                .setVotedFor(if (term.hasVotedFor()) ReplicaId(term.votedFor, term.votedForNumber) else null)
                .build(),
            snapshot,
            entries,
        )
    }

    private fun readSnapshot(): SnapshotEntry? {
        val index = snapshotIndexes().lastOrNull() ?: return null
        val record = SnapshotRecord.parseFrom(metadata(snapshotKey(index)))
        val members = record.members.toView(record.membersIndex)
        val content = if (record.hasReceived()) {
            ReceivedDataCodec.decode(record.received)
        } else {
            SnapshotContent.AppliedData
        }

        val chunk = models.createSnapshotChunkBuilder()
            .setIndex(index)
            .setTerm(record.term)
            .setOperation(content)
            .setSnapshotChunkIndex(0)
            .setSnapshotChunkCount(1)
            .setGroupMembersView(members)
            .build()

        return models.createSnapshotEntryBuilder()
            .setIndex(index)
            .setTerm(record.term)
            .setSnapshotChunks(listOf(chunk))
            .setGroupMembersView(members)
            .build()
    }

    /**
     * Returns the entries that continue [snapshot] and deletes all others. A crash can leave entries
     * from before the snapshot, and MicroRaft will not delete them later. If the log holds a
     * different entry at the snapshot's index, then a leader that lost its term wrote what follows.
     */
    private fun entriesAfter(snapshot: SnapshotEntry?): List<LogEntry> {
        if (snapshot != null) {
            val replaced = database.rocks.get(database.raftLog, logKey(snapshot.index))?.let(LogRecordCodec::decode)
            if (replaced != null && replaced.term != snapshot.term) truncateLogEntriesFrom(snapshot.index)

            truncateLogEntriesUntil(snapshot.index)
        }

        val entries = readLog()
        val expected = (snapshot?.index ?: 0) + 1
        check(entries.isEmpty() || entries.first().index == expected) {
            "the log is damaged: it starts at entry ${entries.first().index} instead of $expected"
        }

        return entries
    }

    private fun snapshotIndexes(): List<Long> {
        val indexes = mutableListOf<Long>()

        database.rocks.newIterator(database.metadata).use { iterator ->
            iterator.seek(snapshotPrefix)

            while (iterator.isValid && iterator.key().startsWith(snapshotPrefix)) {
                indexes += ByteBuffer.wrap(iterator.key(), snapshotPrefix.size, Long.SIZE_BYTES).getLong()
                iterator.next()
            }

            iterator.status()
        }

        return indexes
    }

    private fun readLog(): List<LogEntry> {
        val entries = mutableListOf<LogEntry>()
        val prefix = range.storageKey(ByteArray(0))

        database.rocks.newIterator(database.raftLog).use { iterator ->
            iterator.seek(prefix)

            while (iterator.isValid && iterator.key().startsWith(prefix)) {
                val index = ByteBuffer.wrap(iterator.key(), prefix.size, Long.SIZE_BYTES).getLong()
                val previous = entries.lastOrNull()?.index
                check(previous == null || index == previous + 1) { "the log is damaged: entry $index follows entry $previous" }

                val record = LogRecordCodec.decode(iterator.value())
                entries += models.createLogEntryBuilder()
                    .setIndex(index)
                    .setTerm(record.term)
                    .setOperation(record.operation)
                    .build()
                iterator.next()
            }

            iterator.status()
        }

        return entries
    }

    private fun metadata(key: ByteArray): ByteArray? = database.rocks.get(database.metadata, key)

    private fun write(fill: (WriteBatch) -> Unit) = wrapFailure {
        WriteBatch().use { batch ->
            fill(batch)
            database.write(batch)
        }
    }

    private fun logKey(index: Long): ByteArray = range.storageKey(encode(index))

    private fun snapshotKey(index: Long): ByteArray = snapshotPrefix + encode(index)
}

/**
 * Adds what the Raft group of [newRange] starts with to the [batch] that creates the range on this node. It is a
 * snapshot of the state right after the split, which every node has in common. The data can hold
 * later entries as well. This node has not confirmed those, so nobody relies on it for them.
 */
internal fun putFirstRaftState(batch: WriteBatch, database: NodeDatabase, newRange: KeyRange, members: GroupMembers) {
    GroupMembers.putFirst(batch, database, newRange, members)

    val snapshot = SnapshotRecord.newBuilder().setTerm(FIRST_SPLIT_TERM).setMembers(members.toRecord()).setMembersIndex(0).build()

    batch.put(database.metadata, termKeyOf(newRange), TermRecord.newBuilder().setTerm(FIRST_SPLIT_TERM).build().toByteArray())
    batch.put(database.metadata, snapshotPrefixOf(newRange) + encode(FIRST_SPLIT_INDEX), snapshot.toByteArray())
}

private fun encode(index: Long): ByteArray = ByteBuffer.allocate(Long.SIZE_BYTES).putLong(index).array()

private fun termKeyOf(range: KeyRange) = range.storageKey(TERM_NAME)

private fun snapshotPrefixOf(range: KeyRange) = range.storageKey(SNAPSHOT_NAME)

/** MicroRaft stops the node when its store throws an [IOException]. */
private inline fun wrapFailure(action: () -> Unit) {
    try {
        action()
    } catch (failure: org.rocksdb.RocksDBException) {
        throw IOException("the node's database failed", failure)
    }
}
