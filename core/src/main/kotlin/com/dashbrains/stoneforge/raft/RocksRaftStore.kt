package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.raft.proto.EndpointRecord
import com.dashbrains.stoneforge.raft.proto.MembersRecord
import com.dashbrains.stoneforge.raft.proto.TermRecord
import com.dashbrains.stoneforge.storage.NodeDatabase
import io.microraft.model.impl.DefaultRaftModelFactory
import io.microraft.model.log.LogEntry
import io.microraft.model.log.RaftGroupMembersView
import io.microraft.model.log.SnapshotChunk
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

/** Keeps MicroRaft's log, term and vote in the node's database. */
internal class RocksRaftStore(private val database: NodeDatabase) : RaftStore {

    private val models = DefaultRaftModelFactory()

    override fun persistAndFlushLocalEndpoint(state: RaftEndpointPersistentState) {
        val record = EndpointRecord.newBuilder().setId(state.localEndpoint.nodeId).setVoting(state.isVoting).build()
        putMetadataAndSync(ENDPOINT_KEY, record.toByteArray())
    }

    override fun persistAndFlushInitialGroupMembers(members: RaftGroupMembersView) {
        val record = MembersRecord.newBuilder()
            .addAllMembers(members.members.map { it.nodeId })
            .addAllVotingMembers(members.votingMembers.map { it.nodeId })
            .build()
        putMetadataAndSync(MEMBERS_KEY, record.toByteArray())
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

    override fun truncateLogEntriesUntil(logIndexInclusive: Long) = throw snapshotsUnsupported()

    override fun persistSnapshotChunk(chunk: SnapshotChunk) =
        throw IOException("the log is full at entry ${chunk.index} and snapshots are not implemented")

    override fun deleteSnapshotChunks(logIndex: Long, snapshotChunkCount: Int) = throw snapshotsUnsupported()

    override fun flush() = wrapFailure { database.sync() }

    /** Returns what this node knew before it stopped, or `null` if it never finished its first start. */
    fun restore(): RestoredRaftState? {
        val endpoint = metadata(ENDPOINT_KEY)?.let(EndpointRecord::parseFrom) ?: return null
        val members = metadata(MEMBERS_KEY)?.let(MembersRecord::parseFrom) ?: return null
        // The term is first stored when the node joins or starts an election.
        val term = metadata(TERM_KEY)?.let(TermRecord::parseFrom) ?: TermRecord.getDefaultInstance()

        return RestoredRaftState(
            models.createRaftEndpointPersistentStateBuilder()
                .setLocalEndpoint(NodeId(endpoint.id))
                .setVoting(endpoint.voting)
                .build(),
            models.createRaftGroupMembersViewBuilder()
                .setLogIndex(0)
                .setMembers(members.membersList.map(::NodeId))
                .setVotingMembers(members.votingMembersList.map(::NodeId))
                .build(),
            models.createRaftTermPersistentStateBuilder()
                .setTerm(term.term)
                .setVotedFor(if (term.hasVotedFor()) NodeId(term.votedFor) else null)
                .build(),
            null,
            readLog(),
        )
    }

    private fun readLog(): List<LogEntry> {
        val entries = mutableListOf<LogEntry>()

        database.rocks.newIterator(database.raftLog).use { iterator ->
            iterator.seekToFirst()

            while (iterator.isValid) {
                val index = ByteBuffer.wrap(iterator.key()).getLong()
                val expected = entries.size + 1L
                check(index == expected) { "the log is damaged: expected entry $expected, found $index" }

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

    private fun putMetadataAndSync(key: ByteArray, value: ByteArray) {
        write { batch -> batch.put(database.metadata, key, value) }
        flush()
    }

    private fun write(fill: (WriteBatch) -> Unit) = wrapFailure {
        WriteBatch().use { batch ->
            fill(batch)
            database.write(batch)
        }
    }

    private fun logKey(index: Long): ByteArray = ByteBuffer.allocate(Long.SIZE_BYTES).putLong(index).array()

    private fun snapshotsUnsupported() = UnsupportedOperationException("snapshots are not implemented")
}

/** MicroRaft stops the node when its store throws an [IOException]. */
private inline fun wrapFailure(action: () -> Unit) {
    try {
        action()
    } catch (failure: org.rocksdb.RocksDBException) {
        throw IOException("the node's database failed", failure)
    }
}
