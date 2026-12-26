package com.dashbrains.stoneforge.history

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Condition
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.ScanPage
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LinearizabilityCheckerTest {

    private val key = Bytes.ofUtf8("k")
    private val one = Bytes.ofUtf8("1")
    private val two = Bytes.ofUtf8("2")

    @Test
    fun `accepts either order for overlapping writes`() {
        assertTrue(isLinearizable(put(one, 0, 3), put(two, 1, 2), get(one, 4, 5)))
        assertTrue(isLinearizable(put(one, 0, 3), put(two, 1, 2), get(two, 4, 5)))
    }

    @Test
    fun `rejects a lost acknowledged write`() {
        assertFalse(isLinearizable(put(one, 0, 1), get(null, 2, 3)))
    }

    @Test
    fun `rejects a stale read after a newer one`() {
        assertFalse(isLinearizable(put(one, 0, 1), put(two, 2, 7), get(two, 3, 4), get(one, 5, 6)))
    }

    @Test
    fun `lets an unanswered write take effect late or never, but not twice`() {
        assertTrue(isLinearizable(put(one, 0, null), get(null, 1, 2), get(one, 3, 4)))
        assertTrue(isLinearizable(put(one, 0, null), get(null, 1, 2)))
        assertFalse(isLinearizable(put(one, 0, null), get(one, 1, 2), put(two, 3, 4), get(one, 5, 6)))
    }

    @Test
    fun `lets a delete of a missing key take effect after an overlapping put`() {
        val delete = call(Request.Apply(Write(listOf(Mutation.Delete(key)))), 1, 3, WriteResult.Applied)

        assertTrue(isLinearizable(put(one, 0, 2), delete, get(null, 4, 5)))
    }

    @Test
    fun `tells apart values that only a condition mentions`() {
        val onlyIfOne = Request.Apply(Write(listOf(Mutation.Put(key, two)), listOf(Condition(key, one))))

        assertTrue(isLinearizable(put(one, 0, null), call(onlyIfOne, 1, 2, WriteResult.Applied)))
        assertFalse(isLinearizable(put(two, 0, null), call(onlyIfOne, 1, 2, WriteResult.Applied)))
    }

    @Test
    fun `decides a wrong history with many unanswered writes`() {
        val keys = listOf("k", "l", "m").map(Bytes::ofUtf8)
        val unanswered = List(24) { number ->
            val written = if (number % 4 == 3) keys else listOf(keys[number % 4])
            call(Request.Apply(Write(written.map { Mutation.Put(it, Bytes.ofUtf8("lost$number")) })), 0, null, null)
        }

        assertTrue(isLinearizable(*unanswered.toTypedArray(), put(one, 1, 2), get(one, 3, 4)))
        assertFalse(isLinearizable(*unanswered.toTypedArray(), put(one, 1, 2), get(null, 3, 4)))
    }

    @Test
    fun `knows that a page ends with its range and that no write crosses two`() {
        val checker = LinearizabilityChecker(splitKeys = listOf(Bytes.ofUtf8("m")))
        val last = Bytes.ofUtf8("z")
        val both = Request.Apply(Write(listOf(Mutation.Put(key, one), Mutation.Put(last, one))))
        val page = Request.ReadPage(Scan(Bytes.EMPTY, end = null, limit = 5))
        val crossed = CrossedRanges(Bytes.ofUtf8("m"))

        fun accepts(vararg calls: Call) = checker.isLinearizable(calls.toList())
        assertTrue(accepts(call(both, 0, 1, crossed), get(null, 2, 3)))
        assertFalse(accepts(call(both, 0, 1, crossed), get(one, 2, 3)), "half of the write was applied")
        assertFalse(accepts(call(both, 0, 1, WriteResult.Applied)))

        assertTrue(accepts(put(one, 0, 1), call(page, 2, 3, ScanPage(listOf(Entry(key, one)), nextKey = Bytes.ofUtf8("m")))))
        assertFalse(accepts(put(one, 0, 1), call(page, 2, 3, ScanPage(listOf(Entry(key, one)), nextKey = null))), "the scan ended early")
        assertFalse(accepts(put(one, 0, 1), call(page, 2, 3, ScanPage(listOf(Entry(key, one), Entry(last, one)), nextKey = null))))
    }

    /** The answers of a range may change only once somebody can have split it. */
    @Test
    fun `accepts the bounds of a split only while it can have taken effect`() {
        val middle = Bytes.ofUtf8("m")
        val last = Bytes.ofUtf8("z")
        val both = Request.Apply(Write(listOf(Mutation.Delete(key), Mutation.Delete(last))))
        val page = Request.ReadPage(Scan(Bytes.EMPTY, end = null, limit = 5))
        val whole = ScanPage(emptyList(), nextKey = null)
        val cut = ScanPage(emptyList(), nextKey = middle)
        fun split(start: Long, end: Long?) = call(Request.Split(middle), start, end, WriteResult.Applied)

        assertTrue(isLinearizable(call(page, 0, 1, whole), split(2, 5), call(page, 3, 4, whole), call(page, 6, 7, cut)))
        assertTrue(isLinearizable(split(2, 5), call(page, 3, 4, cut), call(both, 6, 7, CrossedRanges(middle)), split(8, 9)))
        assertFalse(isLinearizable(call(page, 0, 1, cut), split(2, 3)), "the page ended before the split")
        assertFalse(isLinearizable(split(2, 3), call(page, 4, 5, whole)), "the page ignored a finished split")
        assertFalse(isLinearizable(split(2, 3), call(both, 4, 5, WriteResult.Applied)), "a write crossed a finished split")
        assertFalse(isLinearizable(split(0, 9), call(page, 1, 2, cut), call(page, 3, 4, whole)), "a split was undone")

        assertTrue(isLinearizable(split(0, null), call(page, 1, 2, whole), call(page, 3, 4, cut)))
        assertTrue(isLinearizable(split(0, null), call(page, 1, 2, whole)))
    }

    /** A node can know a range and miss that it was cut again. */
    @Test
    fun `a refused write names any range that starts between its keys`() {
        val keys = listOf("a", "h", "p", "z").map(Bytes::ofUtf8)
        val checker = LinearizabilityChecker(splitKeys = keys.drop(1))
        val crossing = Request.Apply(Write(listOf(Mutation.Delete(keys[0]), Mutation.Delete(Bytes.ofUtf8("q")))))

        for ((named, isPossible) in listOf(keys[0] to false, keys[1] to true, keys[2] to true, keys[3] to false)) {
            assertEquals(isPossible, checker.isLinearizable(listOf(call(crossing, 0, 1, CrossedRanges(named)))), "a refusal at $named")
        }
    }

    private fun isLinearizable(vararg calls: Call) = LinearizabilityChecker().isLinearizable(calls.toList())

    private fun put(value: Bytes, start: Long, end: Long?) =
        call(Request.Apply(Write(listOf(Mutation.Put(key, value)))), start, end, WriteResult.Applied)

    private fun get(value: Bytes?, start: Long, end: Long) = call(Request.Get(key), start, end, value)

    private fun call(request: Request, start: Long, end: Long?, response: Any?) = Call(request, start).also {
        it.end = end
        it.response = response
    }
}
