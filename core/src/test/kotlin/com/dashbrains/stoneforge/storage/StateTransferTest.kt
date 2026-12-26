package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.Write
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class StateTransferTest {

    @TempDir
    lateinit var directory: Path

    private val sourceDatabase by lazy { NodeDatabase.open(directory.resolve("source")) }
    private val targetDatabase by lazy { NodeDatabase.open(directory.resolve("target")) }
    private val source by lazy {
        NodeIdentity("n1", setOf("n1"), splitKeys = emptyList()).claim(sourceDatabase)
        AppliedState(sourceDatabase, KeyRange.ALL)
    }
    private val target by lazy { AppliedState(targetDatabase, KeyRange.ALL) }

    @AfterTest
    fun close() {
        sourceDatabase.close()
        targetDatabase.close()
    }

    @Test
    fun `a view does not change when later writes are applied`() {
        source.put(1, "a" to "old", "b" to "old")

        source.view { view ->
            source.put(2, "a" to "new", "c" to "new")

            assertEquals(1, view.read(Bytes.EMPTY, maxBytes = 1_000).appliedIndex)
            assertEquals(entries("a" to "old", "b" to "old"), view.read(Bytes.EMPTY, maxBytes = 1_000).entries)
        }
    }

    @Test
    fun `reads a view in parts of limited size without gaps or repeats`() {
        val expected = (100..199).map { "key$it" to "x".repeat(it) }.toTypedArray()
        source.put(1, *expected)

        source.view { view ->
            val parts = generateSequence(view.read(Bytes.EMPTY, maxBytes = 1_000)) { part ->
                part.nextKey?.let { view.read(it, maxBytes = 1_000) }
            }.toList()

            assertEquals(entries(*expected), parts.flatMap { it.entries })
            assertEquals(true, parts.size > 10, "expected many parts, got ${parts.size}")
        }
    }

    @Test
    fun `ends a page before the limit when its values are large`() {
        source.put(1, "a" to "x".repeat(600), "b" to "x".repeat(600), "c" to "3")

        val page = source.scan(Scan(Bytes.EMPTY, end = null, limit = 10), maxBytes = 1_000)

        assertEquals(listOf("a", "b").map(Bytes::ofUtf8), page.entries.map { it.key })
        assertEquals(Bytes.ofUtf8("c"), page.nextKey)
    }

    @Test
    fun `replaces all data and its index`() {
        source.put(7, "" to "empty key", "b" to "", "c" to "3")
        target.put(2, "a" to "stale", "b" to "stale", "z" to "stale")

        val file = transfer()
        target.replaceWith(file, index = 7)

        assertEquals(entries("" to "empty key", "b" to "", "c" to "3"), target.contents())
        assertEquals(7, target.appliedIndex)

        target.put(8, "c" to "4")
        assertEquals(Bytes.ofUtf8("4"), target.get(Bytes.ofUtf8("c")))
    }

    @Test
    fun `replaces all data with nothing`() {
        source.applyEmpty(7)
        target.put(2, "a" to "stale")

        assertEquals(null, transfer())
        target.replaceWith(file = null, index = 7)

        assertEquals(emptyList(), target.contents())
        assertEquals(7, target.appliedIndex)
    }

    @Test
    fun `can replace the data again after a power loss part way`() {
        source.put(7, "a" to "1", "c" to "3")
        target.put(2, "a" to "stale", "b" to "stale")
        targetDatabase.sync()
        val file = checkNotNull(transfer())

        target.replaceEntries(listOf(file))
        val copy = directory.resolve("copy")
        targetDatabase.copyAfterPowerLoss(directory.resolve("target"), copy)

        NodeDatabase.open(copy).use { recovered ->
            val state = AppliedState(recovered, KeyRange.ALL)
            assertEquals(2, state.appliedIndex)

            state.replaceWith(copy.resolve("received").resolve(file.fileName), index = 7)

            assertEquals(entries("a" to "1", "c" to "3"), state.contents())
        }
    }

    @Test
    fun `an install that fails keeps the old index and can run again`() {
        source.put(7, "a" to "1", "c" to "3")
        target.put(2, "a" to "stale")
        targetDatabase.sync()
        val file = checkNotNull(transfer())

        assertFailsWith<IOException> { target.replaceWith(file.resolveSibling("missing.sst"), index = 7) }
        assertFailsWith<IllegalStateException>("the data is half replaced") { target.get(Bytes.ofUtf8("a")) }
        assertFailsWith<IllegalStateException>("the data is half replaced") { target.contents() }
        val copy = directory.resolve("copy")
        targetDatabase.sync()
        targetDatabase.copyAfterPowerLoss(directory.resolve("target"), copy)

        NodeDatabase.open(copy).use { assertEquals(2, AppliedState(it, KeyRange.ALL).appliedIndex) }
        target.replaceWith(file, index = 7)
        assertEquals(entries("a" to "1", "c" to "3"), target.contents())
    }

    private fun transfer(): Path? {
        val path = targetDatabase.receivedDirectory.resolve("data.sst")
        val file = ReceivedFile(path)

        source.view { view ->
            var start: Bytes? = Bytes.EMPTY
            while (start != null) {
                val part = view.read(start, maxBytes = 1)
                file.append(part.entries)
                start = part.nextKey
            }
        }
        file.finish()

        return if (file.isEmpty) null else path
    }

    private fun AppliedState.view(read: (StateView) -> Unit) = checkNotNull(openView(end = null)).use(read)

    private fun AppliedState.put(index: Long, vararg pairs: Pair<String, String>) {
        apply(index, Write(entries(*pairs).map { Mutation.Put(it.key, it.value) }))
    }

    private fun AppliedState.contents(): List<Entry> = scan(Scan(Bytes.EMPTY, end = null, limit = 1_000)).entries

    private fun entries(vararg pairs: Pair<String, String>) = pairs.map { (key, value) -> Entry(Bytes.ofUtf8(key), Bytes.ofUtf8(value)) }
}
