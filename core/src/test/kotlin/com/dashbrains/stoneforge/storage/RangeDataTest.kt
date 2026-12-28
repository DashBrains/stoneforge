package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.ScanPage
import com.dashbrains.stoneforge.Write
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Several ranges in one database. The keys lie at and around the ends of the ranges. */
class RangeDataTest {

    @TempDir
    lateinit var directory: Path

    private val database by lazy { NodeDatabase.open(directory.resolve("original")) }
    private val ranges = KeyRange.cutAt(listOf("b", "m").map(::bytes))
    private val states by lazy {
        NodeIdentity("n1", setOf("n1"), ranges.drop(1).map { it.start }).claim(database)
        statesIn(database)
    }
    private val ownKeys = listOf(listOf("", "a", "azz"), listOf("b", "b0", "lzz"), listOf("m", "z"))

    @AfterTest
    fun close() = database.close()

    @Test
    fun `each range counts its own entries, also after a restart`() {
        states.forEachIndexed { number, state -> repeat(number + 1) { state.applyEmpty(it + 1L) } }

        assertEquals(listOf(1L, 2L, 3L), states.map { it.appliedIndex })
        assertEquals(listOf(1L, 2L, 3L), statesIn(database).map { it.appliedIndex })
    }

    @Test
    fun `a scan ends with its range and says where the next one starts`() {
        fillAll()

        assertEquals(ScanPage(entries("", "a", "azz"), bytes("b")), states[0].scan(Scan(Bytes.EMPTY, end = null, limit = 10)))
        assertEquals(ScanPage(entries("", "a", "azz"), bytes("b")), states[0].scan(Scan(Bytes.EMPTY, end = null, limit = 3)))
        assertEquals(ScanPage(entries("a", "azz"), bytes("b")), states[0].scan(Scan(bytes("a"), bytes("z"), limit = 10)))
        assertEquals(ScanPage(entries("", "a"), bytes("azz")), states[0].scan(Scan(Bytes.EMPTY, end = null, limit = 2)))
        assertEquals(ScanPage(entries("m", "z"), null), states[2].scan(Scan(bytes("m"), end = null, limit = 10)))
        // Nothing can follow, because the scan ends with the range or before it.
        assertEquals(ScanPage(entries("azz"), null), states[0].scan(Scan(bytes("aa"), bytes("b"), limit = 10)))
        assertEquals(ScanPage(emptyList(), null), states[1].scan(Scan(bytes("c"), bytes("d"), limit = 10)))
        assertEquals(ScanPage(emptyList(), bytes("m")), states[1].scan(Scan(bytes("lzzz"), end = null, limit = 10)))
    }

    @Test
    fun `a view for another node holds only its range`() {
        fillAll()

        for ((number, state) in states.withIndex()) {
            val expected = StatePart(ranges[number].id, appliedIndex = 1, entries(*ownKeys[number].toTypedArray()), nextKey = null, viewEnd = ranges[number].end)
            checkNotNull(state.openView(ranges[number].end)).use { view -> assertEquals(expected, view.read(Bytes.EMPTY, maxBytes = 10_000)) }
        }
        checkNotNull(states[0].openView(ranges[0].end)).use { view -> assertEquals(null, view.read(bytes("azz"), maxBytes = 1).nextKey) }
    }

    @Test
    fun `replacing one range changes no other one`() {
        for (number in ranges.indices) {
            for (hasData in listOf(true, false)) {
                fillAll()
                val expected = states.mapIndexed { other, _ -> if (other != number) ownKeys[other] else listOfNotNull(ownKeys[number].last().takeIf { hasData }) }
                val indexes = states.map { it.appliedIndex }

                states[number].replaceWith(if (hasData) receivedFile(number, ownKeys[number].last()) else null, indexes[number] + 5)

                assertEquals(expected, states.map(::keysOf), "after a replacement of range ${number + 1}, with data: $hasData")
                assertEquals(indexes.mapIndexed { other, index -> if (other == number) index + 5 else index }, statesIn(database).map { it.appliedIndex })
            }
        }
    }

    @Test
    fun `a power loss while one range is replaced leaves the others whole`() {
        fillAll()
        database.sync()
        val file = receivedFile(1, "c")
        states[1].replaceEntries(listOf(file))
        states[0].apply(2, Write(listOf(Mutation.Put(bytes("a"), bytes("new")))))
        database.sync()
        val copy = directory.resolve("copy")
        database.copyAfterPowerLoss(directory.resolve("original"), copy)

        NodeDatabase.open(copy).use { recovered ->
            val afterwards = statesIn(recovered)
            assertEquals(listOf(2L, 1L, 1L), afterwards.map { it.appliedIndex })
            assertEquals(bytes("new"), afterwards[0].get(bytes("a")))
            assertEquals(listOf(ownKeys[0], ownKeys[2]), listOf(afterwards[0], afterwards[2]).map(::keysOf))

            afterwards[1].replaceWith(copy.resolve("received").resolve(file.fileName), index = 7)
            assertEquals(listOf(ownKeys[0], listOf("c"), ownKeys[2]), afterwards.map(::keysOf))
        }
    }

    /** A running read keeps the replacement of its range waiting, and that holds back later reads of the range. */
    @Test
    fun `other ranges answer reads while one is replaced`() {
        fillAll()
        val threads = Executors.newCachedThreadPool()
        val isReading = CountDownLatch(1)
        val endRead = CountDownLatch(1)

        try {
            threads.submit {
                database.read(ranges[1]) {
                    isReading.countDown()
                    endRead.await(10, TimeUnit.SECONDS)
                }
            }
            isReading.await(10, TimeUnit.SECONDS)
            val replacingThread = CompletableFuture<Thread>()
            val replacement = threads.submit {
                replacingThread.complete(Thread.currentThread())
                states[1].replaceWith(file = null, index = 7)
            }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (replacingThread.get(10, TimeUnit.SECONDS).state != Thread.State.WAITING) {
                assertTrue(System.nanoTime() < deadline, "the replacement never waited for the read")
                Thread.sleep(1)
            }

            val others = threads.submit<List<Any?>> { listOf(states[0].get(bytes("a")), keysOf(states[2])) }
            assertEquals(listOf(bytes("value"), ownKeys[2]), others.get(5, TimeUnit.SECONDS))
            assertEquals(false, replacement.isDone)

            endRead.countDown()
            replacement.get(10, TimeUnit.SECONDS)
        } finally {
            endRead.countDown()
            threads.shutdown()
            threads.awaitTermination(10, TimeUnit.SECONDS)
        }
        assertEquals(listOf(ownKeys[0], emptyList(), ownKeys[2]), states.map(::keysOf))
    }

    @Test
    fun `refuses a key of another range`() {
        fillAll()

        assertFailsWith<OutsideRangeException> { states[0].get(bytes("b")) }
        assertFailsWith<OutsideRangeException> { states[0].scan(Scan(bytes("m"), end = null, limit = 1)) }
        assertFailsWith<IllegalStateException> { states[1].apply(9, Write(listOf(Mutation.Put(bytes("c"), Bytes.EMPTY), Mutation.Put(bytes("m"), Bytes.EMPTY)))) }

        assertEquals(ownKeys, states.map(::keysOf))
    }

    private fun fillAll() {
        for ((number, state) in states.withIndex()) {
            state.apply(state.appliedIndex + 1, Write(ownKeys[number].map { Mutation.Put(bytes(it), bytes("value")) }))
        }
    }

    private fun receivedFile(number: Int, key: String): Path {
        val path = database.receivedDirectory.resolve(ReceivedFile.nameOf(ranges[number], transferId = 1, number = 0))
        ReceivedFile(path).run {
            append(entries(key))
            finish()
        }

        return path
    }

    private fun statesIn(database: NodeDatabase) = ranges.map { AppliedState(database, it) }

    private fun keysOf(state: AppliedState): List<String> =
        state.scan(Scan(state.range.start, end = null, limit = 100)).entries.map { it.key.toByteArray().decodeToString() }

    private fun entries(vararg keys: String) = keys.map { Entry(bytes(it), bytes("value")) }

    private fun bytes(text: String) = Bytes.ofUtf8(text)
}
