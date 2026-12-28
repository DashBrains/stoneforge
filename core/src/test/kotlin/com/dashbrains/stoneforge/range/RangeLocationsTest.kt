package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.KeyRange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RangeLocationsTest {
    private val left = Bytes.ofUtf8("m")
    private val right = Bytes.ofUtf8("t")
    private val firstMembers = GroupMembers(setOf("n1", "n2", "n3"), voting = setOf("n1", "n2", "n3"))
    private val newMembers = GroupMembers(setOf("n2", "n3", "n4"), voting = setOf("n2", "n3"))
    private val locations = RangeLocations()

    @Test
    fun `older reports do not widen a range or replace newer members or leaders`() {
        val wide = report(KeyRange.ALL, applied = 6, leader = "n1", term = 5)
        val narrow = report(KeyRange(1, Bytes.EMPTY, left), applied = 7, leader = "n2", term = 4)
            .copy(members = newMembers, membersIndex = 3)
        locations.update("n2", listOf(narrow), emptySet(), full = true)
        locations.update("n1", listOf(wide), emptySet(), full = true)
        locations.update("n3", listOf(narrow.copy(members = firstMembers, membersIndex = 2, leader = "n3", term = 2)), emptySet(), full = true)

        assertEquals(narrow.copy(leader = "n1", term = 5), locations.rangeOf(Bytes.EMPTY))
        assertNull(locations.rangeOf(left))
    }

    @Test
    fun `a later start takes precedence over a stale end and does not route through a gap`() {
        val wide = report(KeyRange.ALL, applied = 5, leader = "n1", term = 3)
        val middle = report(KeyRange(2, left, right), applied = 8, leader = "n3", term = 2)
        locations.update("n1", listOf(wide), emptySet(), full = true)
        locations.update("n3", listOf(middle), emptySet(), full = true)

        assertEquals(wide, locations.rangeOf(Bytes.EMPTY))
        assertEquals(middle, locations.rangeOf(left))
        assertNull(locations.rangeOf(right))
        locations.update("n3", emptyList(), emptySet(), full = true)
        assertEquals(emptySet(), locations.holdersOf(2))
        assertEquals(middle, locations.rangeOf(left))
    }

    private fun report(range: KeyRange, applied: Long, leader: String, term: Int) =
        RangeHolding(range, applied, firstMembers, membersIndex = 0, leader, term)
}
