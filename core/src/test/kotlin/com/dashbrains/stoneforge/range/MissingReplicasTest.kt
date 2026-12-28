package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.raft.ReplicaId
import com.dashbrains.stoneforge.raft.RocksRaftStore
import com.dashbrains.stoneforge.raft.toGroupMembers
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.LocalRange
import com.dashbrains.stoneforge.storage.NodeDatabase
import com.dashbrains.stoneforge.storage.RangeList
import com.dashbrains.stoneforge.storage.copyAfterPowerLoss
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

private const val NEW = "n4"

class MissingReplicasTest {

    @TempDir
    lateinit var directory: Path

    private val first = members("n1 n2 n3")
    private val learning = GroupMembers(first.all + ReplicaId(NEW, 4), first.voting)
    private val lower = KeyRange(1, Bytes.EMPTY, bytes("m"))
    private val upper = KeyRange(2, bytes("m"), end = null)
    private val locations = RangeLocations()
    private val removed = mutableMapOf<Long, Long>()
    private var held = listOf<LocalRange>()
    private val missing = MissingReplicas(NEW, locations, removed::get)

    @Test
    fun `finds the ranges that this node has become a member of`() {
        report(holding(KeyRange.CLUSTER, learning), holding(lower, first), holding(upper, learning))

        assertEquals(listOf(KeyRange.CLUSTER, upper), find())
        held = heldAs(4, KeyRange.CLUSTER, upper)
        assertEquals(emptyList(), find())
    }

    /** The split of the local range will bring it, with the state that the log expects. */
    @Test
    fun `waits while a local range still holds some of the keys`() {
        held = heldAs(4, KeyRange.ALL)
        report(holding(upper, learning))
        assertEquals(emptyList(), find())

        held = heldAs(4, lower)
        assertEquals(listOf(upper), find(), "nothing was reported since, but the split has been applied")
    }

    @Test
    fun `a split that ends during the search is not overlooked`() {
        report(holding(upper, learning))
        var looks = 0

        val found = missing.find { if (looks++ == 0) heldAs(0, lower) else heldAs(0, lower, upper) }

        assertEquals(emptyList(), found, "two replicas of one range")
    }

    /** The local range shows its new end, but the look at the replicas began before the new one was there. That one holds the keys of the reported range. */
    @Test
    fun `a range that overlaps the new half of a split is not created`() {
        val half = KeyRange(3, bytes("m"), end = null)
        val reported = upper.copy(start = bytes("t"))
        report(holding(reported, learning))
        var looks = 0

        val found = missing.find { if (looks++ == 0) heldAs(0, lower) else heldAs(0, lower, half) }

        assertEquals(emptyList(), found, "two replicas hold the same keys")
        held = heldAs(0, lower, half.copy(end = bytes("t")))
        assertEquals(listOf(reported), find())
    }

    /** The reports of the first range are from before the split, and those of the second one from after it. */
    @Test
    fun `takes only one of two missing ranges that overlap`() {
        report(holding(KeyRange.ALL, learning), holding(upper, learning))

        assertEquals(listOf(KeyRange.ALL), find())
        held = heldAs(4, lower)
        assertEquals(listOf(upper), find())
    }

    /** It missed the split and has deleted its replica of the range that was cut. */
    @Test
    fun `a node that keeps a range from its start gets it from a report as well`() {
        val original = members("n1 n2 $NEW")
        report(holding(upper, original, original))

        held = heldAs(0, KeyRange.ALL)
        assertEquals(emptyList(), find(), "the split of the local range would bring it")
        held = emptyList()
        assertEquals(listOf(upper), find())
    }

    /** It would lead at once and tell everybody that the range is empty. */
    @Test
    fun `the only first voter of a range never creates it without data`() {
        val alone = members(NEW)
        report(holding(upper, alone, alone))

        assertEquals(emptyList(), find())
    }

    /** The report can be from before this node left the range. */
    @Test
    fun `a replica that this node has deleted never comes back, but a later one does`() {
        removed[upper.id] = 4
        report(holding(upper, learning))
        assertEquals(emptyList(), find())

        report(holding(upper, GroupMembers(first.all + ReplicaId(NEW, 9), first.voting)).copy(membersIndex = 9))
        assertEquals(listOf(upper), find())
        assertEquals(9, missing.find { held }.single().number)
    }

    @Test
    fun `a later replica waits until the earlier one is gone`() {
        held = heldAs(2, upper)
        report(holding(upper, learning))
        assertEquals(emptyList(), find())

        held = emptyList()
        removed[upper.id] = 2
        assertEquals(listOf(upper), find(), "nothing was reported since, but the earlier replica has been deleted")
    }

    @Test
    fun `a new range survives a power loss without any data and starts as a member without a vote`() {
        val copy = directory.resolve("copy")
        NodeDatabase.open(directory.resolve("original")).use { database ->
            MissingReplicas.store(database, listOf(NewReplica(holding(KeyRange.CLUSTER, learning), 4), NewReplica(holding(upper, learning), 4)))
            database.copyAfterPowerLoss(directory.resolve("original"), copy)
        }

        NodeDatabase.open(copy).use { database ->
            assertEquals(listOf(LocalRange(upper, number = 4, awaitsData = true)), RangeList.read(database))
            for (range in listOf(KeyRange.CLUSTER, upper)) {
                assertEquals(LocalRange(range, number = 4, awaitsData = true), RangeList.find(database, range.id))
                val restored = RocksRaftStore(database, range, ReplicaId(NEW, 4), founders = emptySet()).restore()
                assertEquals(first, restored.initialGroupMembers.toGroupMembers())
                assertFalse(restored.localEndpointPersistentState.isVoting)
                assertNull(restored.snapshotEntry)
                assertEquals(0, restored.termPersistentState.term)
            }
        }
    }

    @Test
    fun `a range that a split created starts with the same state as on the other nodes`() {
        val original = members("n1 n2 $NEW")

        NodeDatabase.open(directory.resolve("original")).use { database ->
            MissingReplicas.store(database, listOf(NewReplica(holding(upper, original, original), 0)))
            val restored = RocksRaftStore(database, upper, ReplicaId(NEW, 0), founders = emptySet()).restore()

            assertEquals(1, restored.termPersistentState.term)
            assertEquals(1L to 1, restored.snapshotEntry?.let { it.index to it.term })
            assertEquals(original, restored.snapshotEntry?.groupMembersView?.toGroupMembers())
        }
    }

    private fun find(): List<KeyRange> = missing.find { held }.map(NewReplica::range)

    private fun heldAs(number: Long, vararg ranges: KeyRange) = ranges.map { LocalRange(it, number) }

    private fun report(vararg holdings: RangeHolding) = locations.update("n1", holdings.toList(), emptySet(), full = true)

    private fun holding(range: KeyRange, members: GroupMembers, firstMembers: GroupMembers = first) =
        RangeHolding(range, firstMembers, members, membersIndex = 4, leader = "n1", term = 1)

    private fun members(ids: String) = ids.split(" ").toSet().let(GroupMembers::first)

    private fun bytes(text: String) = Bytes.ofUtf8(text)
}
