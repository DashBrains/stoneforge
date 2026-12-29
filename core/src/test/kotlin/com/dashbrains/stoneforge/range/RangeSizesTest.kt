package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.simulation.EventLoop
import com.dashbrains.stoneforge.storage.KeyRange
import org.rocksdb.RocksDBException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val MIB = 1024 * 1024L

class RangeSizesTest {
    private val loop = EventLoop()
    private val boundary = Bytes.ofUtf8("m")
    private var ranges = listOf(KeyRange.CLUSTER, KeyRange.ALL)
    private var bytes = 5 * MIB
    private val measured = mutableListOf<Long>()
    private var failing = false

    private val sizes = RangeSizes({ ranges }, ::estimate, loop.executor)

    @Test
    fun `a size is seldom measured and rounded`() {
        assertNull(sizes[KeyRange.ALL])
        assertEquals(0, sizes[KeyRange.CLUSTER])
        sizes.start()
        loop.runFor(2_500)
        assertEquals(5 * MIB, sizes[KeyRange.ALL])

        bytes = 100 * MIB + 5
        loop.runFor(5_000)
        assertEquals(5 * MIB, sizes[KeyRange.ALL])
        loop.runFor(10_000)
        assertEquals(104 * MIB, sizes[KeyRange.ALL])
    }

    /** The size from before the split would count the data of the new range twice. */
    @Test
    fun `a range that was cut has no size until it is measured again`() {
        sizes.start()
        loop.runFor(2_500)

        ranges = KeyRange.cutAt(listOf(boundary))
        assertNull(sizes[ranges.first()])
        loop.runFor(2_000)

        assertEquals(5 * MIB, sizes[ranges.first()])
        assertEquals(5 * MIB, sizes[ranges.last()])
    }

    @Test
    fun `many ranges are measured in turn, a few in each second`() {
        ranges = KeyRange.cutAt((100..298).map { Bytes.ofUtf8("$it") })
        sizes.start()

        loop.runFor(1_000)
        assertEquals(21, measured.size)
        loop.runFor(9_000)
        assertEquals(ranges.map { it.id }.toSet(), measured.toSet())
        loop.runFor(20_000)
        assertTrue(measured.size <= 3 * 210, "${measured.size}")
        assertTrue(measured.groupingBy { it }.eachCount().values.all { it >= 2 }, "a range was left out")
    }

    @Test
    fun `a range that cannot be measured does not stop the others`() {
        failing = true
        sizes.start()
        loop.runFor(3_000)
        assertNull(sizes[KeyRange.ALL])

        failing = false
        loop.runFor(2_000)
        assertEquals(5 * MIB, sizes[KeyRange.ALL])
    }

    @Test
    fun `nothing is measured after the end`() {
        sizes.start()
        loop.runFor(1_500)
        val before = measured.size
        sizes.close()
        loop.runFor(60_000)

        assertEquals(before, measured.size)
    }

    @Test
    fun `a size at the border between two rounded ones stays as it is`() {
        val border = 68 * MIB
        assertEquals(64 * MIB, steadySize(border - 1, last = null))
        assertEquals(72 * MIB, steadySize(border, last = null))

        assertEquals(64 * MIB, steadySize(border, last = 64 * MIB))
        assertEquals(72 * MIB, steadySize(border - 1, last = 72 * MIB))
        assertEquals(72 * MIB, steadySize(72 * MIB, last = 64 * MIB))
        assertEquals(0, steadySize(MIB - 1, last = 0))
    }

    @Test
    fun `the rounding changes a size by at most a tenth, except for small ones`() {
        assertEquals(0, coarseSize(0))
        assertEquals(0, coarseSize(MIB / 2 - 1))
        assertEquals(MIB, coarseSize(MIB / 2))
        for (size in generateSequence(5 * MIB) { it + it / 7 }.takeWhile { it < 1L shl 45 }) {
            val difference = Math.abs(coarseSize(size) - size)
            assertTrue(difference <= size / 10, "$size became ${coarseSize(size)}")
        }
    }

    private fun estimate(range: KeyRange): Long {
        if (failing) throw RocksDBException("broken")

        measured += range.id
        return bytes
    }
}
