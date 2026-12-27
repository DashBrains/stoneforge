package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.AutoSplit
import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.KeyGrouping
import com.dashbrains.stoneforge.storage.KeyRange
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SplitSearchTest {

    @Test
    fun `groups start at the fixed prefix or through the first delimiter`() {
        val prefix = KeyGrouping.FixedPrefix(2)
        assertEquals(Bytes.EMPTY, prefix.startOf(Bytes.EMPTY))
        assertEquals(bytes(0xff), prefix.startOf(bytes(0xff)))
        assertEquals(bytes(0xff, 0xff), prefix.startOf(bytes(0xff, 0xff, 0xff)))

        val delimiter = KeyGrouping.DelimitedPrefix(bytes(0xff, 0xff))
        assertEquals(Bytes.EMPTY, delimiter.startOf(Bytes.EMPTY))
        assertEquals(bytes(0, 0xff, 1), delimiter.startOf(bytes(0, 0xff, 1)))
        assertEquals(bytes(0, 0xff, 0xff), delimiter.startOf(bytes(0, 0xff, 0xff, 0xff, 0xff)))
    }

    @Test
    fun `cuts a range that has just passed the limit at the group edge nearest to its middle`() {
        assertEquals(SplitChoice.At(bytes(2)), search(limit = 100, sizes = listOf(20, 35, 30, 25)))
        assertEquals(SplitChoice.At(bytes(1)), search(limit = 100, sizes = listOf(40, 50, 20)))
        assertEquals(SplitChoice.BelowLimit, search(limit = 100, sizes = listOf(40, 40, 20)))
    }

    @Test
    fun `stops reading a very large range soon after the limit`() {
        val search = SplitSearch(AutoSplit(100, KeyGrouping.FixedPrefix(1)))
        val read = (0..255).takeWhile { group ->
            search.add(bytes(group, 0), 10)
            !search.isDone
        }

        assertEquals(10, read.size)
        assertEquals(SplitChoice.At(bytes(5)), search.choice)
    }

    @Test
    fun `cuts next to a group above the limit only if enough lies on the other side`() {
        assertEquals(SplitChoice.NoPlace, search(limit = 100, sizes = listOf(500)))
        assertEquals(SplitChoice.NoPlace, search(limit = 100, sizes = listOf(500, 9)))
        assertEquals(SplitChoice.NoPlace, search(limit = 100, sizes = listOf(9, 500)))
        assertEquals(SplitChoice.At(bytes(1)), search(limit = 100, sizes = listOf(500, 5, 5)))
        assertEquals(SplitChoice.At(bytes(2)), search(limit = 100, sizes = listOf(5, 5, 500)))
    }

    @Test
    fun `random splits lie inside the range and keep every group together`() {
        val random = Random(713)
        val groupings = listOf(
            KeyGrouping.EachKey, KeyGrouping.FixedPrefix(1), KeyGrouping.FixedPrefix(3),
            KeyGrouping.DelimitedPrefix(bytes(0xff)), KeyGrouping.DelimitedPrefix(bytes(0, 0xff)),
        )
        var splitCount = 0

        repeat(1_000) {
            val universe = (List(100) { bytes(*IntArray(random.nextInt(7)) { listOf(0, 1, 2, 0xff).random(random) }) } +
                listOf(Bytes.EMPTY, bytes(0xff, 0xff, 0xff))).distinct().sorted()
            // Either end can lie inside a group, as after a split that a caller asked for.
            val start = universe.random(random)
            val range = KeyRange(1, start, end = (universe.filter { it > start } + listOf(null)).random(random))
            val keys = universe.filter { it in range && random.nextBoolean() }.map { it to random.nextLong(200) }
            val total = keys.sumOf { it.second }
            val limit = 1 + random.nextLong(5_000)

            for (grouping in groupings) {
                val choice = search(AutoSplit(limit, grouping), keys)
                assertEquals(total <= limit, choice == SplitChoice.BelowLimit)
                fun bytesBefore(cut: Bytes) = keys.filter { it.first < cut }.sumOf { it.second }
                val places = keys.map { grouping.startOf(it.first) }.distinct().drop(1).map(::bytesBefore)
                    .filter { it * 10 >= limit && (total - it) * 10 >= limit }
                if (total > limit) assertEquals(places.isEmpty(), choice == SplitChoice.NoPlace)
                val key = (choice as? SplitChoice.At)?.key ?: continue
                splitCount++

                assertTrue(key > range.start && key in range)
                assertTrue(universe.groupBy(grouping::startOf).values.all { group -> group.map { it < key }.distinct().size == 1 })

                assertTrue(bytesBefore(key) in places)
                assertEquals(places.minOf { abs(it - limit / 2.0) }, abs(bytesBefore(key) - limit / 2.0))
            }
        }
        assertTrue(splitCount > 500, "too few splits to prove anything: $splitCount")
    }

    /** Searches groups of one key each, which have these [sizes]. */
    private fun search(limit: Long, sizes: List<Long>): SplitChoice =
        search(AutoSplit(limit, KeyGrouping.FixedPrefix(1)), sizes.mapIndexed { index, size -> bytes(index, 7) to size })

    private fun search(settings: AutoSplit, keys: List<Pair<Bytes, Long>>): SplitChoice {
        val search = SplitSearch(settings)
        for ((key, size) in keys) if (!search.isDone) search.add(key, size)

        return search.choice
    }

    private fun bytes(vararg values: Int): Bytes = Bytes.of(ByteArray(values.size) { values[it].toByte() })
}
