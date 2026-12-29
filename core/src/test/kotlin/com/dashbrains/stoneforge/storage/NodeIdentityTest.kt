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
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NodeIdentityTest {

    @TempDir
    lateinit var directory: Path

    private val splitKeys = listOf("b", "m").map(Bytes::ofUtf8)
    private val identity = NodeIdentity("n1", setOf("n1", "n2", "n3"), splitKeys)

    @Test
    fun `accepts the same identity again, also after a power loss`() {
        val original = directory.resolve("original")
        val copy = directory.resolve("copy")
        val stored = NodeDatabase.open(original).use { database ->
            val created = identity.claim(database)
            assertNotEquals(0L, created.instanceId)
            assertEquals(created, identity.copy(members = setOf("n3", "n2", "n1")).claim(database))
            database.copyAfterPowerLoss(original, copy)
            created
        }

        NodeDatabase.open(copy).use { database ->
            assertEquals(stored, NodeIdentity.read(database, identity.nodeId))
            assertEquals(stored, identity.claim(database))
            assertEquals(KeyRange.cutAt(splitKeys), RangeList.read(database).map { it.range })
            assertRefused(database, identity.copy(nodeId = "n2"), "n1")
        }
        NodeDatabase.open(directory.resolve("empty")).use { database ->
            assertNotEquals(stored.instanceId, identity.claim(database).instanceId)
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

    @Test
    fun `a node that crashed while it joined goes on as the same instance`() {
        val original = directory.resolve("original")
        val copy = directory.resolve("copy")
        val instanceId = NodeDatabase.open(original).use { database ->
            NodeIdentity.prepareToJoin(database, "n4").also { database.copyAfterPowerLoss(original, copy) }
        }

        NodeDatabase.open(copy).use { database ->
            assertEquals(instanceId, NodeIdentity.prepareToJoin(database, "n4"))
            assertTrue(NodeIdentity.isJoining(database, "n4"))
            assertNull(NodeIdentity.read(database, "n4"), "it does not belong to a cluster yet")
            assertFailsWith<IllegalStateException> { NodeIdentity.prepareToJoin(database, "n5") }

            val nodes = NodeList(9, mapOf("n4" to ClusterNode("n4", address = null, instanceId)))
            val joined = identity.copy(nodeId = "n4", instanceId = instanceId).claim(database, nodes)
            assertEquals(joined, NodeIdentity.read(database, "n4"))
            assertEquals(nodes, StoredNodeList(database, joined).current)
            assertFalse(NodeIdentity.isJoining(database, "n4"))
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

    @Test
    fun `refuses the earlier format, in which replicas had no numbers`() = NodeDatabase.open(directory).use { database ->
        identity.claim(database)
        val key = "node_identity".encodeToByteArray()
        val older = NodeIdentityRecord.parseFrom(database.rocks.get(database.metadata, key)).toBuilder()
            .setFormatVersion(6).build()
        WriteBatch().use { batch ->
            batch.put(database.metadata, key, older.toByteArray())
            database.write(batch)
        }

        assertRefused(database, identity, "this data has format 6, but this version reads only format 8")
    }

    @Test
    fun `reopens its assigned ranges after power loss and refuses a different copy count`() {
        val founders = setOf("n5", "n3", "n1", "n2", "n4")
        val keys = listOf("c", "f", "m", "t").map(Bytes::ofUtf8)
        val partial = NodeIdentity("n1", founders, keys, copies = 3)
        val original = directory.resolve("original")
        val recovered = directory.resolve("recovered")
        val allRanges = KeyRange.cutAt(keys)

        assertEquals(setOf("n4", "n5", "n1"), firstRangeMembers(founders, 3, rangeIndex = 3))
        assertEquals(founders, firstRangeMembers(founders, 7, rangeIndex = 3))
        NodeDatabase.open(original).use { database ->
            partial.claim(database)
            database.copyAfterPowerLoss(original, recovered)
        }

        NodeDatabase.open(recovered).use { database ->
            assertEquals(3, partial.claim(database).copies)
            assertEquals(listOf(allRanges[0], allRanges[3], allRanges[4]), RangeList.read(database).map { it.range })
            assertRefused(database, partial.copy(copies = 5), "created with 3 copies")
            assertNotNull(RangeList.find(database, KeyRange.CLUSTER.id), "the first founders keep the list of nodes")
            assertNull(StateView.open(database, allRanges.first(), end = null))
            checkNotNull(StateView.open(database, allRanges.first(), end = keys.first())).use { view ->
                assertEquals(allRanges.first().id, view.read(Bytes.EMPTY, 1_000).rangeId)
            }
        }
    }

    @Test
    fun `only its first members have the list of nodes, and a node that joined has no range at all`() {
        val founders = (1..5).map { "n$it" }.toSet()
        for (id in founders + "n6") NodeDatabase.open(directory.resolve(id)).use { database ->
            NodeIdentity(id, founders, splitKeys, instanceId = 1).claim(database)

            assertEquals(id in setOf("n1", "n2", "n3"), RangeList.find(database, KeyRange.CLUSTER.id) != null, id)
            assertEquals(id == "n6", RangeList.read(database).isEmpty(), id)
        }
    }

    @Test
    fun `refuses an even number of copies`() {
        for (copies in listOf(-1, 0, 2, 4)) assertFailsWith<IllegalArgumentException> { identity.copy(copies = copies) }
        assertEquals(3, identity.copy(copies = 5).votersPerRange, "three founders cannot give a range five voters")
    }

    @Test
    fun `refuses overlapping local ranges`() = NodeDatabase.open(directory).use { database ->
        identity.claim(database)
        WriteBatch().use { batch ->
            RangeList.put(batch, database, LocalRange(KeyRange(99, Bytes.ofUtf8("a"), Bytes.ofUtf8("z"))))
            database.write(batch)
        }

        assertFailsWith<IllegalStateException> { RangeList.read(database) }
        Unit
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
    fun `whatever decides the placement changes the hash`() {
        val lists = listOf(emptyList(), listOf("ab"), listOf("a", "b"), listOf("b"), listOf("abc"), listOf("a", "bc"), listOf("ab", "c"))
        val identities = lists.map { identity.copy(splitKeys = it.map(Bytes::ofUtf8)) } +
            identity.copy(copies = 1) + identity.copy(members = setOf("n1", "n2")) + identity.copy(members = setOf("n1", "n2", "n4"))

        assertEquals(identities.size, identities.map { it.placementHash() }.toSet().size)
        assertEquals(identity.placementHash(), identity.copy(nodeId = "n2", members = setOf("n3", "n2", "n1"), instanceId = 9).placementHash())
    }

    private fun assertRefused(database: NodeDatabase, other: NodeIdentity, reason: String) {
        val failure = assertFailsWith<IllegalStateException> { other.claim(database) }
        assertContains(checkNotNull(failure.message), reason)
    }
}
