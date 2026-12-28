package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.raft.ReplicaId
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.RemovedReplicas
import com.dashbrains.stoneforge.storage.copyAfterPowerLoss
import org.junit.jupiter.api.io.TempDir
import org.rocksdb.WriteBatch
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RemovedMembersTest {

    @TempDir
    lateinit var directory: Path

    private val first = GroupMembers.first(setOf("n1", "n2", "n3"))
    private val later = ReplicaId("n4", 9)

    @Test
    fun `a list from before the replica joined says nothing about it`() {
        assertFalse(report(first, membersIndex = 0).proveRemovalOf(later))
        assertFalse(report(first, membersIndex = 8).proveRemovalOf(later))
    }

    /** Its number is one above the index of the list that it was added to, so no committed list has this index without it. */
    @Test
    fun `a list without the replica counts from its number on`() {
        assertTrue(report(first, membersIndex = 9).proveRemovalOf(later))
        assertTrue(report(first, membersIndex = 30).proveRemovalOf(later))
    }

    @Test
    fun `a list with the replica proves nothing, whether it votes or not`() {
        assertFalse(report(GroupMembers(first.all + later, first.voting), membersIndex = 9).proveRemovalOf(later))
        assertFalse(report(GroupMembers(first.all + later, first.voting + later), membersIndex = 30).proveRemovalOf(later))
    }

    @Test
    fun `another replica of the same node does not stand for the one that left`() {
        val returned = GroupMembers(first.all + ReplicaId("n4", 20), first.voting)

        assertTrue(report(returned, membersIndex = 20).proveRemovalOf(later))
        assertFalse(report(returned, membersIndex = 20).proveRemovalOf(ReplicaId("n4", 20)))
        assertFalse(report(first, membersIndex = 9).proveRemovalOf(ReplicaId("n4", 20)), "an earlier list lacks the replica that came back")
    }

    @Test
    fun `a member from the start of the range left if any list lacks it`() {
        val without = GroupMembers(first.all - ReplicaId("n3", 0), first.voting - ReplicaId("n3", 0))

        assertFalse(report(first, membersIndex = 0).proveRemovalOf(ReplicaId("n3", 0)))
        assertTrue(report(without, membersIndex = 0).proveRemovalOf(ReplicaId("n3", 0)))
        assertTrue(report(without, membersIndex = 12).proveRemovalOf(ReplicaId("n3", 0)))
    }

    /** The first bytes of the last ID read like the name of the note. */
    @Test
    fun `the notes about deleted replicas stay apart and survive a power loss`() {
        val ids = listOf(KeyRange.CLUSTER.id, 1L, Long.MIN_VALUE, -1L, 0x72656d6f7665645fL)
        val copy = directory.resolve("copy")
        NodeDatabase.open(directory.resolve("original")).use { database ->
            WriteBatch().use { batch ->
                ids.forEachIndexed { position, id -> RemovedReplicas.put(batch, database, id, position * 10L) }
                database.write(batch)
            }
            database.sync()
            database.copyAfterPowerLoss(directory.resolve("original"), copy)
        }

        NodeDatabase.open(copy).use { database ->
            assertEquals(listOf<Long?>(0, 10, 20, 30, 40), ids.map { RemovedReplicas.highestNumber(database, it) })
            assertNull(RemovedReplicas.highestNumber(database, 2))
        }
    }

    private fun report(members: GroupMembers, membersIndex: Long) =
        RangeHolding(KeyRange.ALL, first, members, membersIndex, leader = "n1", term = 1)
}
