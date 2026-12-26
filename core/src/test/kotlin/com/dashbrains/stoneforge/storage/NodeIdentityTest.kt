package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.raft.proto.NodeIdentityRecord
import org.junit.jupiter.api.io.TempDir
import org.rocksdb.WriteBatch
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

class NodeIdentityTest {

    @TempDir
    lateinit var directory: Path

    private val splitKeys = listOf("b", "m").map(Bytes::ofUtf8)
    private val identity = NodeIdentity("n1", setOf("n1", "n2", "n3"), splitKeys)

    @Test
    fun `accepts the same identity again, also after a power loss`() {
        val original = directory.resolve("original")
        val copy = directory.resolve("copy")
        NodeDatabase.open(original).use { database ->
            identity.claim(database)
            identity.copy(members = setOf("n3", "n2", "n1")).claim(database)
            database.copyAfterPowerLoss(original, copy)
        }

        NodeDatabase.open(copy).use { database ->
            identity.claim(database)
            assertRefused(database, identity.copy(nodeId = "n2"), "n1")
        }
    }

    @Test
    fun `refuses another node, other members and other split keys`() = NodeDatabase.open(directory).use { database ->
        identity.claim(database)

        assertRefused(database, identity.copy(nodeId = "n2"), "belongs to node n1")
        assertRefused(database, identity.copy(members = setOf("n1")), "belongs to a cluster of")
        for (other in listOf(emptyList(), splitKeys.take(1), splitKeys + Bytes.ofUtf8("z"), listOf("b", "n").map(Bytes::ofUtf8))) {
            assertRefused(database, identity.copy(splitKeys = other), "other split keys")
        }
    }

    /** Before the first format with an identity, a node stored its endpoint first. */
    @Test
    fun `refuses data in an older format`() = NodeDatabase.open(directory).use { database ->
        WriteBatch().use { batch ->
            batch.put(database.metadata, "raft_endpoint".encodeToByteArray(), byteArrayOf(1))
            database.write(batch)
        }

        assertRefused(database, identity, "older format")
    }

    /** The format before splits, whose keys held the ID of a range in 4 bytes. */
    @Test
    fun `refuses data from before ranges could be split`() = NodeDatabase.open(directory).use { database ->
        identity.claim(database)
        val key = "node_identity".encodeToByteArray()
        val older = NodeIdentityRecord.parseFrom(database.rocks.get(database.metadata, key)).toBuilder().setFormatVersion(2).build()
        WriteBatch().use { batch ->
            batch.put(database.metadata, key, older.toByteArray())
            database.write(batch)
        }

        assertRefused(database, identity, "this data has format 2, but this version reads only format 3")
    }

    @Test
    fun `cuts the keys into ranges without gaps`() {
        val ranges = KeyRange.cutAt(splitKeys)

        assertEquals(listOf(KeyRange(1, Bytes.EMPTY, splitKeys[0]), KeyRange(2, splitKeys[0], splitKeys[1]), KeyRange(3, splitKeys[1], null)), ranges)
        for (key in listOf("", "a", "b", "b0", "l", "m", "zz").map(Bytes::ofUtf8)) assertEquals(1, ranges.count { key in it })
        assertEquals(listOf(KeyRange.ALL), KeyRange.cutAt(emptyList()))
    }

    @Test
    fun `refuses split keys that are empty, unsorted or repeated`() {
        for (invalid in listOf(listOf(""), listOf("", "a"), listOf("b", "a"), listOf("a", "a"))) {
            assertFailsWith<IllegalArgumentException> { KeyRange.cutAt(invalid.map(Bytes::ofUtf8)) }
        }
    }

    @Test
    fun `different split keys have different fingerprints`() {
        val lists = listOf(emptyList(), listOf("ab"), listOf("a", "b"), listOf("b"), listOf("abc"), listOf("a", "bc"), listOf("ab", "c"))
        val fingerprints = lists.map { KeyRange.fingerprint(it.map(Bytes::ofUtf8)) }

        assertEquals(lists.size, fingerprints.toSet().size)
        assertEquals(KeyRange.fingerprint(splitKeys), KeyRange.fingerprint(splitKeys.toList()))
        assertNotEquals(0, KeyRange.fingerprint(emptyList()), "a message without a fingerprint would pass")
    }

    private fun assertRefused(database: NodeDatabase, other: NodeIdentity, reason: String) {
        val failure = assertFailsWith<IllegalStateException> { other.claim(database) }
        assertContains(checkNotNull(failure.message), reason)
    }
}
