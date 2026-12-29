package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.KeyRange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class RangeLocationsTest {
    private val left = Bytes.ofUtf8("m")
    private val right = Bytes.ofUtf8("t")
    private val firstMembers = GroupMembers.first(setOf("n1", "n2", "n3"), voting = setOf("n1", "n2", "n3"))
    private val newMembers = GroupMembers.first(setOf("n2", "n3", "n4"), voting = setOf("n2", "n3"))
    private val locations = RangeLocations()

    @Test
    fun `older reports do not widen a range or replace newer members or leaders`() {
        val wide = report(KeyRange.ALL, leader = "n1", term = 5)
        val narrow = report(KeyRange(1, Bytes.EMPTY, left), leader = "n2", term = 4)
            .copy(members = newMembers, membersIndex = 3)
        locations.update("n2", listOf(narrow), emptySet(), full = true)
        locations.update("n1", listOf(wide), emptySet(), full = true)
        locations.update("n3", listOf(narrow.copy(members = firstMembers, membersIndex = 2, leader = "n3", term = 2)), emptySet(), full = true)

        assertEquals(narrow.copy(leader = "n1", term = 5), locations.rangeOf(Bytes.EMPTY))
        assertNull(locations.rangeOf(left))
    }

    @Test
    fun `a range keeps its narrowest end in whatever order the reports arrive`() {
        locations.update("n1", listOf(report(KeyRange.ALL, leader = "n1", term = 5)), emptySet(), full = true)
        locations.update("n2", listOf(report(KeyRange(1, Bytes.EMPTY, right), leader = "n1", term = 5)), emptySet(), full = true)
        locations.update("n3", listOf(report(KeyRange(1, Bytes.EMPTY, left), leader = "n1", term = 5)), emptySet(), full = true)
        assertEquals(KeyRange(1, Bytes.EMPTY, left), locations[1]?.range)

        locations.update("n1", listOf(report(KeyRange(1, Bytes.EMPTY, right), leader = "n1", term = 5)), emptySet(), full = true)
        assertEquals(KeyRange(1, Bytes.EMPTY, left), locations[1]?.range)
    }

    @Test
    fun `a later start takes precedence over a stale end and does not route through a gap`() {
        val wide = report(KeyRange.ALL, leader = "n1", term = 3)
        val middle = report(KeyRange(2, left, right), leader = "n3", term = 2)
        locations.update("n1", listOf(wide), emptySet(), full = true)
        locations.update("n3", listOf(middle), emptySet(), full = true)

        assertEquals(wide, locations.rangeOf(Bytes.EMPTY))
        assertEquals(middle, locations.rangeOf(left))
        assertNull(locations.rangeOf(right))
        locations.update("n3", emptyList(), emptySet(), full = true)
        assertEquals(emptySet(), locations.holdersOf(2))
        assertEquals(middle, locations.rangeOf(left))
    }

    @Test
    fun `the range with the list of nodes is known but never found by a key`() {
        val cluster = report(KeyRange.CLUSTER, leader = "n2", term = 1)
        val all = report(KeyRange.ALL, leader = "n1", term = 3)
        locations.update("n1", listOf(cluster), emptySet(), full = true)
        assertNull(locations.rangeOf(Bytes.EMPTY))

        locations.update("n1", listOf(all, cluster), emptySet(), full = true)

        assertEquals(listOf(cluster, all), locations.all)
        assertEquals(cluster, locations[KeyRange.CLUSTER.id])
        assertEquals(all, locations.rangeOf(Bytes.EMPTY))
        assertEquals(mapOf("n1" to 1), locations.leaderCounts(), "it counts as a range that somebody leads")
    }

    /** Counting it for everybody would let one range without a majority stop the balancing of all others. */
    @Test
    fun `a range without a known leader counts for its voters only`() {
        val lost = report(KeyRange(1, Bytes.EMPTY, left), leader = "n1", term = 3).copy(members = newMembers, leader = null)
        val led = report(KeyRange(2, left, null), leader = "n1", term = 3)

        locations.update("n1", listOf(lost, led), emptySet(), full = true)

        assertEquals(mapOf("n1" to 1, "n2" to 1, "n3" to 1), locations.leaderCounts())
    }

    /** A node that is no longer a member can still have its files, and they no longer change. */
    @Test
    fun `the size of a range is the largest that a member has reported`() {
        val report = report(KeyRange.ALL, leader = "n2", term = 1).copy(members = newMembers, membersIndex = 1)
        locations.update("n2", listOf(report), emptySet(), full = true)
        assertNull(locations.sizeOf(1), "the node has not measured it yet")

        for ((node, size) in mapOf("n1" to 90L, "n2" to 10L, "n3" to 30L)) locations.update(node, listOf(report.copy(sizeBytes = size)), emptySet(), full = true)
        assertEquals(30, locations.sizeOf(1))
        locations.update("n3", emptyList(), emptySet(), full = true)

        assertEquals(10, locations.sizeOf(1))
        assertNull(locations.sizeOf(2))
    }

    @Test
    fun `the list stays the same object until a report changes something`() {
        val report = report(KeyRange.ALL, leader = "n1", term = 3)
        locations.update("n1", listOf(report), emptySet(), full = true)
        val before = locations.all

        locations.update("n1", listOf(report), emptySet(), full = true)
        assertSame(before, locations.all)
    }

    private fun report(range: KeyRange, leader: String, term: Int) =
        RangeHolding(range, firstMembers, firstMembers, membersIndex = 0, leader, term)
}
