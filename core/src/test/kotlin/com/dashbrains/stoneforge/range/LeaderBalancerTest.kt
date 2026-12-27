package com.dashbrains.stoneforge.range

import kotlin.test.Test
import kotlin.test.assertEquals

class LeaderBalancerTest {

    @Test
    fun `a gap of one leaves the leaders where they are`() {
        assertEquals(emptyList(), leadershipTargets(ownCount = 3, mapOf("b" to 2, "c" to 3), unknownCount = 0))
    }

    @Test
    fun `offers the fewest leaders first and includes only nodes at least two behind`() {
        val targets = leadershipTargets(ownCount = 6, mapOf("b" to 4, "c" to 7, "d" to 0, "e" to 5, "f" to 2), unknownCount = 0)

        assertEquals(listOf("d", "f", "b"), targets)
    }

    @Test
    fun `counts a range without a known leader for every other node`() {
        val otherCounts = mapOf("b" to 1, "c" to 3)

        assertEquals(listOf("b"), leadershipTargets(ownCount = 5, otherCounts, unknownCount = 2))
        assertEquals(emptyList(), leadershipTargets(ownCount = 5, otherCounts, unknownCount = 3))
    }
}
