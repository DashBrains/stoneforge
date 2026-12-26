package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import kotlin.test.Test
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

    private fun isLinearizable(vararg calls: Call) = LinearizabilityChecker.isLinearizable(calls.toList())

    private fun put(value: Bytes, start: Long, end: Long?) =
        call(Request.Apply(Write(listOf(Mutation.Put(key, value)))), start, end, WriteResult.Applied)

    private fun get(value: Bytes?, start: Long, end: Long) = call(Request.Get(key), start, end, value)

    private fun call(request: Request, start: Long, end: Long?, response: Any?) = Call(request, start).also {
        it.end = end
        it.response = response
    }
}
