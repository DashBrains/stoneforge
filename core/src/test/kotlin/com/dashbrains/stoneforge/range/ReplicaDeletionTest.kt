package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.raft.Replica
import com.dashbrains.stoneforge.raft.put
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.NodeIdentity
import com.dashbrains.stoneforge.storage.RangeLeftException
import com.dashbrains.stoneforge.storage.RangeList
import com.dashbrains.stoneforge.storage.RemovedReplicas
import com.dashbrains.stoneforge.storage.copyAfterPowerLoss
import org.junit.jupiter.api.io.TempDir
import org.rocksdb.WriteBatch
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.util.HexFormat
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** One node keeps three ranges and the list of nodes, and deletes one of them. The first bytes of each key are those of its range. */
class ReplicaDeletionTest {

    @TempDir
    lateinit var directory: Path

    private val identity = NodeIdentity("n1", setOf("n1"), listOf("h", "p").map(Bytes::ofUtf8))
    private val original by lazy { directory.resolve("original") }
    private val ranges = KeyRange.cutAt(identity.splitKeys)

    @Test
    fun `deletes the first range and nothing of its neighbour`() = deleteAndCompare(ranges[0])

    @Test
    fun `deletes the range in the middle and nothing of its neighbours`() = deleteAndCompare(ranges[1])

    /** It has no end, so its last key has to go as well. */
    @Test
    fun `deletes the last range and nothing of its neighbour`() = deleteAndCompare(ranges[2])

    @Test
    fun `deletes the internal range and nothing of the store`() = deleteAndCompare(KeyRange.CLUSTER)

    /** The power fails right before the deletion and right after it. In the first case, the next start finds a complete replica and deletes it again. */
    private fun deleteAndCompare(range: KeyRange) {
        val (before, after) = listOf("before", "after").map(directory::resolve)
        var expected = emptyMap<String, Map<String, String>>()

        run(original) { database, replicas ->
            for (key in listOf("a", "b", "h", "i", "p", "z")) assertEquals(WriteResult.Applied, replicas.store.put(bytes(key), bytes(key)).get(10, TimeUnit.SECONDS))
            assertEquals(WriteResult.Applied, checkNotNull(replicas.cluster).put(bytes("n1"), bytes("n1")).get(10, TimeUnit.SECONDS))
            leaveBehind(database, range)
            val replica = replicas.replicaOf(range)
            end(replica)
            database.sync()
            database.copyAfterPowerLoss(original, before)
            expected = contentsOf(database).withoutThoseOf(range)

            replica.delete().get(10, TimeUnit.SECONDS)
            database.copyAfterPowerLoss(original, after)
        }

        NodeDatabase.open(before).use { assertNotEquals(expected, contentsOf(it), "the test looks at nothing that belongs to the range") }
        NodeDatabase.open(after).use { requireDeleted(it, range, expected) }
        run(before) { database, replicas ->
            val replica = replicas.replicaOf(range)
            assertTrue(replica.canServe, "a crash before the deletion damaged the replica")
            end(replica)
            replica.delete().get(10, TimeUnit.SECONDS)
            assertEquals(0, RemovedReplicas.highestNumber(database, range.id))
        }
        val remaining = ranges + KeyRange.CLUSTER - range
        for (data in listOf(before, after)) run(data) { database, replicas ->
            assertEquals(remaining.toSet(), (replicas.ranges + listOfNotNull(replicas.cluster?.range)).toSet())
            for (kept in remaining.filterNot(KeyRange::isCluster)) {
                val key = kept.start.takeIf { it != Bytes.EMPTY } ?: bytes("a")
                assertEquals(key, replicas.store.get(key).get(10, TimeUnit.SECONDS))
            }
            assertEquals(emptyList(), database.receivedDirectory.listDirectoryEntries().filter { it.name.startsWith("${range.label}-") })
        }
    }

    @Test
    fun `a crash after the deletion leaves no received file for good`() {
        run(original) { _, _ -> }
        val received = original.resolve("received")
        for (name in listOf("77-1-0.sst", "77-1-1.sst.ingest")) Files.createFile(received.resolve(name))

        run(original) { _, _ -> assertEquals(emptyList(), received.listDirectoryEntries()) }
    }

    @Test
    fun `a replica on its way out sends its calls on and does not stop the others`() = run(original) { _, replicas ->
        val key = bytes("h")
        replicas.store.put(key, key).get(10, TimeUnit.SECONDS)
        val replica = replicas.replicaOf(ranges[1])

        replica.leave().get(10, TimeUnit.SECONDS)
        for (consistency in Consistency.entries) {
            assertIs<RangeLeftException>(assertFailsWith<ExecutionException> { replica.get(key, consistency).get(10, TimeUnit.SECONDS) }.cause)
        }
        assertIs<RangeLeftException>(assertFailsWith<ExecutionException> { replica.put(key, key).get(10, TimeUnit.SECONDS) }.cause)
        assertEquals(null, replica.holding())

        replica.stop().get(10, TimeUnit.SECONDS)
        assertIs<RangeLeftException>(assertFailsWith<ExecutionException> { replica.get(key).get(10, TimeUnit.SECONDS) }.cause)
        assertEquals(false, replicas.isStopping)
        assertEquals(WriteResult.Applied, replicas.store.put(bytes("a"), key).get(10, TimeUnit.SECONDS))
    }

    /** The log of the replica can still be on the disk. A new replica of the range would start with it. */
    @Test
    fun `a replica that could not be deleted keeps its place until the node stops`() = run(original) { database, replicas ->
        val replica = replicas.replicaOf(ranges[1])
        val locations = RangeLocations()
        val others = GroupMembers.first(setOf("n2"))
        locations.update("n2", listOf(RangeHolding(ranges[1], others, others, membersIndex = 5, leader = "n2", term = 1)), emptySet(), full = true)
        val failed = CompletableFuture<Set<Replica>>()
        lateinit var removed: RemovedMembers
        removed = RemovedMembers("n1", locations, takeOut = { true }) { failed.complete(removed.replicas) }
        // The deletion refuses to run without the record of the range.
        WriteBatch().use { batch ->
            RangeList.delete(batch, database, ranges[1].id)
            database.write(batch)
        }

        removed.retire(listOf(replica))

        assertEquals(setOf(replica), failed.get(10, TimeUnit.SECONDS))
        removed.awaitIdle().get(10, TimeUnit.SECONDS)
        assertEquals(setOf(replica), removed.replicas)
    }

    private fun requireDeleted(database: NodeDatabase, range: KeyRange, expected: Map<String, Map<String, String>>) {
        val left = contentsOf(database)
        val note = left.getValue("metadata") - expected.getValue("metadata").keys

        assertEquals(1, note.size, "besides the note, something new is there: $note")
        assertEquals(0, RemovedReplicas.highestNumber(database, range.id))
        assertEquals(expected, left + ("metadata" to left.getValue("metadata") - note.keys))
    }

    /** What a replacement of the data and a transfer would leave. */
    private fun leaveBehind(database: NodeDatabase, range: KeyRange) {
        Files.createFile(database.receivedDirectory.resolve("${range.label}-1-0.sst"))
    }

    private fun end(replica: Replica) {
        replica.leave().get(10, TimeUnit.SECONDS)
        replica.stop().get(10, TimeUnit.SECONDS)
    }

    private fun NodeReplicas.replicaOf(range: KeyRange): Replica = this[range.id]

    private fun run(data: Path, use: (NodeDatabase, NodeReplicas) -> Unit) = runSingleNode(identity, data, use = use)

    /** Every entry of the database by its column family, in hexadecimal. */
    private fun contentsOf(database: NodeDatabase): Map<String, Map<String, String>> {
        val families = mapOf(
            "store" to database.userData, "log" to database.raftLog, "metadata" to database.metadata, "cluster" to database.dataOf(KeyRange.CLUSTER),
        )

        return families.mapValues { (_, family) ->
            val entries = mutableMapOf<String, String>()
            database.rocks.newIterator(family).use { iterator ->
                iterator.seekToFirst()
                while (iterator.isValid) {
                    entries[HexFormat.of().formatHex(iterator.key())] = HexFormat.of().formatHex(iterator.value())
                    iterator.next()
                }
                iterator.status()
            }
            entries
        }
    }

    /** Written without the names that the production code gives its keys, so that it finds what that code forgets. */
    private fun Map<String, Map<String, String>>.withoutThoseOf(range: KeyRange): Map<String, Map<String, String>> {
        val id = HexFormat.of().formatHex(ByteBuffer.allocate(Long.SIZE_BYTES).putLong(range.id).array())
        val isOwn = { family: String, key: String ->
            when (family) {
                "store" -> !range.isCluster && Bytes.of(HexFormat.of().parseHex(key)) in range
                "cluster" -> range.isCluster
                else -> key.startsWith(id) || key == HexFormat.of().formatHex("range/".encodeToByteArray()) + id
            }
        }

        return mapValues { (family, entries) -> entries.filterKeys { !isOwn(family, it) } }
    }

    private fun bytes(text: String) = Bytes.ofUtf8(text)
}
