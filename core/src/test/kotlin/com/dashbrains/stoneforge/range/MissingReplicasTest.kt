package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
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
    private val learning = GroupMembers(setOf("n1", "n2", "n3", NEW), voting = setOf("n1", "n2", "n3"))
    private val lower = KeyRange(1, Bytes.EMPTY, bytes("m"))
    private val upper = KeyRange(2, bytes("m"), end = null)
    private val locations = RangeLocations()
    private val missing = MissingReplicas(NEW, locations)
    private var held = listOf<KeyRange>()

    @Test
    fun `finds the ranges that this node has become a member of`() {
        report(holding(KeyRange.CLUSTER, learning), holding(lower, first), holding(upper, learning))

        assertEquals(listOf(KeyRange.CLUSTER, upper), find())
        held = listOf(KeyRange.CLUSTER, upper)
        assertEquals(emptyList(), find())
    }

    /** The split of the local range will bring it, with the state that the log expects. */
    @Test
    fun `waits while a local range still holds some of the keys`() {
        held = listOf(KeyRange.ALL)
        report(holding(upper, learning))
        assertEquals(emptyList(), find())

        held = listOf(lower)
        assertEquals(listOf(upper), find(), "nothing was reported since, but the split has been applied")
    }

    @Test
    fun `a split that ends during the search is not overlooked`() {
        report(holding(upper, learning))
        var looks = 0

        val found = missing.find { if (looks++ == 0) listOf(lower) else listOf(lower, upper) }

        assertEquals(emptyList(), found, "two replicas of one range")
    }

    /** The reports of the first range are from before the split, and those of the second one from after it. */
    @Test
    fun `takes only one of two missing ranges that overlap`() {
        report(holding(KeyRange.ALL, learning), holding(upper, learning))

        assertEquals(listOf(KeyRange.ALL), find())
        held = listOf(lower)
        assertEquals(listOf(upper), find())
    }

    /** It voted from the first entry on, so an empty replica would have forgotten what it had confirmed. */
    @Test
    fun `a node that voted at the start of a range never creates it`() {
        val original = members("n1 n2 $NEW")
        report(holding(upper, original, original))

        assertEquals(emptyList(), find())
    }

    @Test
    fun `a new range survives a power loss without any data and starts as a member without a vote`() {
        val copy = directory.resolve("copy")
        NodeDatabase.open(directory.resolve("original")).use { database ->
            MissingReplicas.store(database, listOf(holding(KeyRange.CLUSTER, learning), holding(upper, learning)))
            database.copyAfterPowerLoss(directory.resolve("original"), copy)
        }

        NodeDatabase.open(copy).use { database ->
            assertEquals(listOf(LocalRange(upper, isHalfReplaced = true)), RangeList.read(database))
            for (range in listOf(KeyRange.CLUSTER, upper)) {
                assertEquals(true, RangeList.holds(database, range) && RangeList.isHalfReplaced(database, range))
                val restored = RocksRaftStore(database, range, NEW, founders = emptySet()).restore()
                assertEquals(first, restored.initialGroupMembers.toGroupMembers())
                assertFalse(restored.localEndpointPersistentState.isVoting)
                assertNull(restored.snapshotEntry)
                assertEquals(0, restored.termPersistentState.term)
            }
        }
    }

    private fun find(): List<KeyRange> = missing.find { held }.map(RangeHolding::range)

    private fun report(vararg holdings: RangeHolding) = locations.update("n1", holdings.toList(), emptySet(), full = true)

    private fun holding(range: KeyRange, members: GroupMembers, firstMembers: GroupMembers = first) =
        RangeHolding(range, appliedIndex = 5, firstMembers, members, membersIndex = 4, leader = "n1", term = 1)

    private fun members(ids: String) = ids.split(" ").toSet().let { GroupMembers(it, voting = it) }

    private fun bytes(text: String) = Bytes.ofUtf8(text)
}
