package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.raft.proto.EndpointRecord
import com.dashbrains.stoneforge.raft.proto.MembersRecord
import com.dashbrains.stoneforge.raft.proto.ReceivedDataRecord
import com.dashbrains.stoneforge.raft.proto.SnapshotRecord
import com.dashbrains.stoneforge.raft.proto.TermRecord
import com.dashbrains.stoneforge.storage.NodeDatabase
import io.microraft.model.impl.DefaultRaftModelFactory
import io.microraft.model.log.LogEntry
import io.microraft.model.log.RaftGroupMembersView
import io.microraft.model.log.SnapshotChunk
import io.microraft.model.log.SnapshotEntry
import io.microraft.model.persistence.RaftEndpointPersistentState
import io.microraft.model.persistence.RaftTermPersistentState
import io.microraft.persistence.RaftStore
import io.microraft.persistence.RestoredRaftState
import org.rocksdb.WriteBatch
import java.io.IOException
import java.nio.ByteBuffer

private val ENDPOINT_KEY = "raft_endpoint".encodeToByteArray()
private val MEMBERS_KEY = "raft_members".encodeToByteArray()
private val TERM_KEY = "raft_term".encodeToByteArray()
private val SNAPSHOT_PREFIX = "raft_snapshot/".encodeToByteArray()

/** Keeps MicroRaft's log, term, vote and snapshot markers in the node's database. */
internal class RocksRaftStore(
    private val database: NodeDatabase,
    private val keyPrefix: ByteArray = ByteArray(0),
    private val onInitialSync: ((Long, Long) -> Unit)? = null,
    private val syncWal: () -> Unit = database::sync,
) : RaftStore {

    private val models = DefaultRaftModelFactory()
    private val snapshotPrefix = keyPrefix + SNAPSHOT_PREFIX

    override fun persistAndFlushLocalEndpoint(state: RaftEndpointPersistentState) {
        val record = EndpointRecord.newBuilder().setId(state.localEndpoint.nodeId).setVoting(state.isVoting).build()
        putMetadataAndSync(ENDPOINT_KEY, record.toByteArray(), onInitialSync)
    }

    override fun persistAndFlushInitialGroupMembers(members: RaftGroupMembersView) {
        putMetadataAndSync(MEMBERS_KEY, members.toRecord().toByteArray(), onInitialSync)
    }

    override fun persistAndFlushTerm(state: RaftTermPersistentState) {
        val record = TermRecord.newBuilder().setTerm(state.term)
        state.votedFor?.let { record.setVotedFor(it.nodeId) }
        putMetadataAndSync(TERM_KEY, record.build().toByteArray())
    }

    override fun persistLogEntries(entries: List<LogEntry>) = write { batch ->
        entries.forEach { entry ->
            val operation = entry.operation as? LogOperation
                ?: throw IOException("cannot store a ${entry.operation.javaClass.name} in the log")
            batch.put(database.raftLog, logKey(entry.index), LogRecordCodec.encode(entry.term, operation))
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
            is SnapshotContent.ReceivedData -> record.setReceived(
                ReceivedDataRecord.newBuilder().setAppliedIndex(content.appliedIndex).apply { content.fileName?.let(::setFile) },
            )
            null -> throw IOException("cannot store a ${chunk.operation.javaClass.name} as a snapshot")
        }

        write { batch -> batch.put(database.metadata, snapshotKey(chunk.index), record.build().toByteArray()) }
    }

    override fun deleteSnapshotChunks(logIndex: Long, snapshotChunkCount: Int) = write { batch ->
        batch.delete(database.metadata, snapshotKey(logIndex))
    }

    override fun flush() = wrapFailure(syncWal)

    /** Returns what this node knew before it stopped, or `null` if it never finished its first start. */
    fun restore(): RestoredRaftState? {
        val endpoint = metadata(ENDPOINT_KEY)?.let(EndpointRecord::parseFrom) ?: return null
        val members = metadata(MEMBERS_KEY)?.let(MembersRecord::parseFrom) ?: return null
        // The term is first stored when the node joins or starts an election.
        val term = metadata(TERM_KEY)?.let(TermRecord::parseFrom) ?: TermRecord.getDefaultInstance()
        val snapshot = readSnapshot()

        return RestoredRaftState(
            models.createRaftEndpointPersistentStateBuilder()
                .setLocalEndpoint(NodeId(endpoint.id))
                .setVoting(endpoint.voting)
                .build(),
            members.toView(logIndex = 0),
            models.createRaftTermPersistentStateBuilder()
                .setTerm(term.term)
                .setVotedFor(if (term.hasVotedFor()) NodeId(term.votedFor) else null)
                .build(),
            snapshot,
            entriesAfter(snapshot),
        )
    }

    private fun readSnapshot(): SnapshotEntry? {
        val index = snapshotIndexes().lastOrNull() ?: return null
        val record = SnapshotRecord.parseFrom(database.rocks.get(database.metadata, snapshotKey(index)))
        val members = record.members.toView(record.membersIndex)
        val content = if (record.hasReceived()) {
            record.received.run { SnapshotContent.ReceivedData(appliedIndex, if (hasFile()) file else null) }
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

        database.rocks.newIterator(database.raftLog).use { iterator ->
            iterator.seek(keyPrefix)

            while (iterator.isValid && iterator.key().startsWith(keyPrefix)) {
                val index = ByteBuffer.wrap(iterator.key(), keyPrefix.size, Long.SIZE_BYTES).getLong()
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

    private fun metadata(key: ByteArray): ByteArray? = database.rocks.get(database.metadata, keyPrefix + key)

    private fun putMetadataAndSync(key: ByteArray, value: ByteArray, timing: ((Long, Long) -> Unit)? = null) {
        write { batch -> batch.put(database.metadata, keyPrefix + key, value) }
        val before = if (timing != null) System.nanoTime() else 0
        flush()
        timing?.invoke(before, System.nanoTime())
    }

    private fun write(fill: (WriteBatch) -> Unit) = wrapFailure {
        WriteBatch().use { batch ->
            fill(batch)
            database.write(batch)
        }
    }

    private fun logKey(index: Long): ByteArray = keyPrefix + indexBytes(index)

    private fun snapshotKey(index: Long): ByteArray = snapshotPrefix + indexBytes(index)

    private fun indexBytes(index: Long): ByteArray = ByteBuffer.allocate(Long.SIZE_BYTES).putLong(index).array()

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
        size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }
}

/** MicroRaft stops the node when its store throws an [IOException]. */
private inline fun wrapFailure(action: () -> Unit) {
    try {
        action()
    } catch (failure: org.rocksdb.RocksDBException) {
        throw IOException("the node's database failed", failure)
    }
}
