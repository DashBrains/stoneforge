package com.dashbrains.stoneforge.history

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
import kotlin.io.path.appendText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HistoryFileTest {

    @TempDir
    lateinit var directory: Path

    private val path by lazy { directory.resolve("calls.history") }
    private val a = Bytes.ofUtf8("a")
    private val b = Bytes.ofUtf8("b")

    @Test
    fun `keeps answered calls exactly`() {
        val write = Write(listOf(Mutation.Put(a, b), Mutation.Delete(b)), listOf(Condition(a, null), Condition(b, a)))
        val calls = listOf(
            Request.Get(a) to b,
            Request.Get(a) to null,
            Request.Get(a) to Bytes.EMPTY,
            Request.Get(Bytes.EMPTY) to Bytes.ofUtf8("~"),
            Request.Get(a) to Bytes.of(byteArrayOf(-1, 0, 9, 10, 44, 61)),
            Request.ReadPage(Scan(Bytes.EMPTY, a, limit = 3)) to ScanPage(listOf(Entry(Bytes.EMPTY, Bytes.EMPTY)), nextKey = null),
            Request.ReadPage(Scan(a, end = null, limit = 2)) to ScanPage(listOf(Entry(a, b), Entry(b, a)), nextKey = null),
            Request.ReadPage(Scan(a, b, limit = 1)) to ScanPage(emptyList(), nextKey = b),
            Request.Apply(write) to WriteResult.Applied,
            Request.Apply(write) to WriteResult.ConditionFailed(b),
            Request.Apply(write) to CrossedRanges(b),
            Request.Split(b) to WriteResult.Applied,
        )

        val history = HistoryFile(path)
        calls.forEach { (request, response) -> history.answered(history.started(request), response) }

        val read = HistoryFile.read(path)
        assertEquals(calls, read.map { it.request to it.response })
        assertTrue(read.all { it.start <= checkNotNull(it.end) })
    }

    @Test
    fun `leaves out calls without effect and keeps calls without an answer`() {
        val history = HistoryFile(path)
        history.hadNoEffect(history.started(Request.Get(a)))
        history.outcomeUnknown(history.started(Request.Apply(Write(listOf(Mutation.Delete(a))))))
        history.started(Request.Get(b))
        // The process was killed while it wrote this line.
        path.appendText("answered\t2\t99")

        val calls = HistoryFile.read(path)

        assertEquals(listOf(null, null), calls.map { it.end })
        assertEquals(listOf(true, false), calls.map { it.isOutcomeUnknown })
        assertEquals(Request.Get(b), calls.last().request)
    }
}
