package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Condition
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.ScanPage
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AppliedStateTest {

    @TempDir
    lateinit var directory: Path

    private val database by lazy { NodeDatabase.open(directory) }
    private val state by lazy { AppliedState(database, KeyRange.ALL) }
    private var nextIndex = 1L

    @AfterTest
    fun close() = database.close()

    @Test
    fun `applies a batch in order`() {
        apply(put("a", "1"), put("b", "2"), Mutation.Delete(key("a")), put("b", "3"))

        assertNull(state.get(key("a")))
        assertEquals(key("3"), state.get(key("b")))
    }

    @Test
    fun `writes nothing when one condition fails`() {
        apply(put("a", "1"))

        val write = Write(listOf(put("a", "2"), put("b", "2")), listOf(Condition(key("a"), key("1")), Condition(key("c"), key("x"))))

        assertEquals(WriteResult.ConditionFailed(key("c")), state.apply(nextIndex, write))
        assertEquals(key("1"), state.get(key("a")))
        assertNull(state.get(key("b")))
        assertEquals(nextIndex, state.appliedIndex)
    }

    @Test
    fun `tells an empty value from a missing key`() {
        apply(put("a", ""))

        assertEquals(Bytes.EMPTY, state.get(key("a")))
        assertEquals(
            WriteResult.ConditionFailed(key("a")),
            state.apply(nextIndex, Write(listOf(put("a", "1")), listOf(Condition(key("a"), expectedValue = null)))),
        )
    }

    @Test
    fun `reads many keys in the order asked and ends early once the answer is large`() {
        apply(put("a", "1"), put("b", "2"))

        assertEquals(listOf(key("2"), null, key("1"), key("2")), state.getMany(listOf(key("b"), key("x"), key("a"), key("b"))))
        assertEquals(listOf<Bytes?>(key("2")), state.getMany(listOf(key("b"), key("a")), maxBytes = 1))
    }

    @Test
    fun `scans one page at a time up to an exclusive end`() {
        apply(put("a", "1"), put("b", "2"), put("c", "3"), put("d", "4"))

        assertEquals(ScanPage(listOf(entry("a", "1"), entry("b", "2")), nextKey = key("c")), state.scan(Scan(key("a"), key("d"), 2)))
        assertEquals(ScanPage(listOf(entry("c", "3")), nextKey = null), state.scan(Scan(key("c"), key("d"), 2)))
        assertEquals(ScanPage(listOf(entry("d", "4")), nextKey = null), state.scan(Scan(key("cc"), end = null, limit = 1)))
    }

    @Test
    fun `scans in the order that Bytes compares`() {
        val random = Random(42)
        val keys = List(500) { Bytes.of(random.nextBytes(random.nextInt(17))) }.distinct()
        apply(*keys.map { Mutation.Put(it, Bytes.EMPTY) }.toTypedArray())

        assertEquals(keys.sorted(), state.scan(Scan(Bytes.EMPTY, end = null, limit = 1_000)).entries.map { it.key })
    }

    private fun apply(vararg mutations: Mutation) = state.apply(nextIndex++, Write(mutations.toList()))

    private fun key(text: String) = Bytes.ofUtf8(text)

    private fun put(key: String, value: String) = Mutation.Put(key(key), key(value))

    private fun entry(key: String, value: String) = Entry(key(key), key(value))
}
