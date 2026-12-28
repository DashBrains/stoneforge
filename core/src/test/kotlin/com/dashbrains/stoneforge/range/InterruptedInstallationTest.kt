package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.raft.ReplicaId
import com.dashbrains.stoneforge.raft.RocksRaftStore
import com.dashbrains.stoneforge.raft.SnapshotContent
import com.dashbrains.stoneforge.raft.membersView
import com.dashbrains.stoneforge.raft.snapshotChunk
import com.dashbrains.stoneforge.storage.AppliedState
import com.dashbrains.stoneforge.storage.FIRST_SPLIT_INDEX
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.NodeIdentity
import com.dashbrains.stoneforge.storage.ReceivedFile
import com.dashbrains.stoneforge.storage.ReceivedRange
import com.dashbrains.stoneforge.storage.copyAfterPowerLoss
import io.microraft.model.impl.DefaultRaftModelFactory
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.listDirectoryEntries
import kotlin.test.Test
import kotlin.test.assertEquals

/** Starts a node that lost power while it installed the data of a range that was cut twice on the other nodes. */
class InterruptedInstallationTest {

    @TempDir
    lateinit var directory: Path

    private val identity = NodeIdentity("n1", setOf("n1"), splitKeys = emptyList())

    @Test
    fun `a start after a power loss finishes the installation and serves every range`() {
        val original = directory.resolve("original")
        val copies = listOf("recorded", "deleted", "loaded").map(directory::resolve)

        NodeDatabase.open(original).use { database ->
            identity.claim(database)
            val state = AppliedState(database, KeyRange.ALL).apply { apply(1, Write(listOf("a", "g", "m", "z").map(::put))) }
            val received = receive(database)

            recordSnapshot(database, received)
            database.copyAfterPowerLoss(original, copies[0])
            state.replaceEntries(emptyList())
            database.copyAfterPowerLoss(original, copies[1])
            state.replaceEntries(received.fileNames.map(database.receivedDirectory::resolve))
            database.copyAfterPowerLoss(original, copies[2])
        }

        for (copy in copies) {
            // The second start finds the finished installation.
            repeat(2) { start -> runSingleNode(identity, copy) { database, replicas -> verify(database, replicas, "$copy, start $start") } }
        }
    }

    private fun verify(database: NodeDatabase, replicas: NodeReplicas, case: String) {
        assertEquals(listOf("", "m", "t").map(::bytes), replicas.ranges.map { it.start }, case)
        assertEquals(emptyList(), database.receivedDirectory.listDirectoryEntries(), case)

        val found = listOf("", "m", "t").map { start ->
            replicas.store.scan(Scan(bytes(start), end = null, limit = 100)).get(10, TimeUnit.SECONDS).entries.map { it.key }
        }
        assertEquals(KEYS.map { keys -> keys.map(::bytes) }, found, case)

        for (key in KEYS.flatten()) assertEquals(WriteResult.Applied, replicas.store.write(Write(listOf(put(key)))).get(10, TimeUnit.SECONDS), case)
    }

    /** Leaves the files of a finished transfer. The other nodes have deleted the keys "g" and "m". */
    private fun receive(database: NodeDatabase): SnapshotContent.ReceivedData {
        val names = KEYS.mapIndexed { number, keys ->
            ReceivedFile.nameOf(KeyRange.ALL, transferId = 1, number).also { name ->
                ReceivedFile(database.receivedDirectory.resolve(name)).run {
                    append(keys.map { Entry(bytes(it), bytes("value")) })
                    finish()
                }
            }
        }
        val members = GroupMembers.first(setOf("n1"), voting = setOf("n1"))
        val following = listOf(ReceivedRange(77, bytes("m"), FIRST_SPLIT_INDEX, names[1], members), ReceivedRange(9, bytes("t"), FIRST_SPLIT_INDEX, names[2], members))

        return SnapshotContent.ReceivedData(SNAPSHOT_INDEX, names[0], following)
    }

    /** What MicroRaft stores before it installs the data. */
    private fun recordSnapshot(database: NodeDatabase, received: SnapshotContent.ReceivedData) {
        val store = RocksRaftStore(database, KeyRange.ALL, ReplicaId("n1", 0), setOf("n1"))
        store.persistAndFlushTerm(DefaultRaftModelFactory().createRaftTermPersistentStateBuilder().setTerm(1).build())
        store.persistSnapshotChunk(snapshotChunk(SNAPSHOT_INDEX, term = 1, received, membersView(listOf(ReplicaId("n1", 0)))))
        store.flush()
    }

    private fun put(key: String) = Mutation.Put(bytes(key), bytes("value"))

    private fun bytes(text: String) = Bytes.ofUtf8(text)

    private companion object {
        const val SNAPSHOT_INDEX = 20L

        /** The keys that each of the three ranges holds on the other nodes. */
        val KEYS = listOf(listOf("a", "b"), listOf("n"), listOf("z"))
    }
}
