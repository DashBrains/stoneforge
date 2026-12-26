package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.Write
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

private const val READER_COUNT = 4

/** Reads with real threads while another thread changes, replaces or closes the data. */
class ConcurrentReadsTest {

    @TempDir
    lateinit var directory: Path

    private val database by lazy { NodeDatabase.open(directory) }
    private val state by lazy { AppliedState(database, KeyRange.ALL) }
    private val threads = Executors.newCachedThreadPool()
    private val keys = (100 until 600).map { Bytes.ofUtf8("key$it") }
    private val everything = Scan(Bytes.EMPTY, end = null, limit = 1_000)

    @AfterTest
    fun close() {
        threads.shutdownNow()
        threads.awaitTermination(10, TimeUnit.SECONDS)
        database.close()
    }

    @Test
    fun `an entry is applied only once its data can be read`() {
        state.apply(1, writeOf(1))

        whileReading({
            val index = state.appliedIndex
            check(numberIn(state.get(keys.first())) >= index) { "entry $index is applied, but its data is missing" }
        }) {
            for (index in 2L..3_000) state.apply(index, Write(listOf(Mutation.Put(keys.first(), valueOf(index)))))
        }
    }

    @Test
    fun `a page never shows half of a write`() {
        state.apply(1, writeOf(1))

        whileReading({ requireOneVersion(state.scan(everything).entries) }) {
            for (index in 2L..300) state.apply(index, writeOf(index))
        }
    }

    @Test
    fun `no read sees half replaced data`() {
        state.apply(1, writeOf(1))

        whileReading({
            requireOneVersion(state.scan(everything).entries)
            check(null !in state.getMany(keys)) { "a key is missing" }
            checkNotNull(state.get(keys.last())) { "the last key is missing" }
        }) {
            for (index in 2L..60) state.replaceWith(receivedFile(index), index)
        }
    }

    @Test
    fun `a replacement waits for a running read`() {
        state.apply(1, writeOf(1))
        val file = receivedFile(2)

        val replacement = whileOneReadRuns { threads.submit { state.replaceWith(file, index = 2) } }

        replacement.get(10, TimeUnit.SECONDS)
        assertEquals(valueOf(2), state.get(keys.first()))
    }

    @Test
    fun `closing waits for a running read and refuses later ones`() {
        val closing = whileOneReadRuns { threads.submit { database.close() } }

        closing.get(10, TimeUnit.SECONDS)
        assertFailsWith<IllegalStateException> { state.get(keys.first()) }
        assertFailsWith<IllegalStateException> { state.scan(everything) }
    }

    /** A read of a closed database would end this process instead of the test. */
    @Test
    fun `reads end with an error when the database closes`() {
        state.apply(1, writeOf(1))
        val isReading = CountDownLatch(READER_COUNT)
        val readers = List(READER_COUNT) {
            threads.submit<Throwable> {
                state.scan(everything)
                isReading.countDown()
                var failure: Throwable? = null
                while (failure == null) failure = runCatching { state.get(keys.first()); state.scan(everything) }.exceptionOrNull()
                failure
            }
        }
        isReading.await(10, TimeUnit.SECONDS)

        database.close()

        for (reader in readers) assertEquals("the database is closed", reader.get(10, TimeUnit.SECONDS).message)
    }

    /** Starts [change] while a read holds the database, and checks that the change does not end before the read does. */
    private fun whileOneReadRuns(change: () -> Future<*>): Future<*> {
        state.appliedIndex
        val isReading = CountDownLatch(1)
        val endRead = CountDownLatch(1)
        val reader = threads.submit {
            database.read(KeyRange.ALL) {
                isReading.countDown()
                endRead.await(10, TimeUnit.SECONDS)
            }
        }
        isReading.await(10, TimeUnit.SECONDS)

        val running = change()
        try {
            assertFailsWith<TimeoutException>("the change did not wait") { running.get(200, TimeUnit.MILLISECONDS) }
        } finally {
            endRead.countDown()
        }
        reader.get(10, TimeUnit.SECONDS)

        return running
    }

    /** Repeats [read] on several threads for as long as [change] runs. */
    private fun whileReading(read: () -> Unit, change: () -> Unit) {
        val isReading = CountDownLatch(READER_COUNT)
        val isDone = CountDownLatch(1)
        val readers = List(READER_COUNT) {
            threads.submit {
                do {
                    read()
                    isReading.countDown()
                } while (isDone.count > 0)
            }
        }
        isReading.await(10, TimeUnit.SECONDS)

        try {
            change()
        } finally {
            isDone.countDown()
        }
        for (reader in readers) reader.get(10, TimeUnit.SECONDS)
    }

    private fun requireOneVersion(entries: List<Entry>) {
        check(entries.size == keys.size) { "a page holds ${entries.size} of ${keys.size} keys" }
        check(entries.distinctBy { it.value }.size == 1) { "a page mixes several versions" }
    }

    private fun writeOf(index: Long) = Write(keys.map { Mutation.Put(it, valueOf(index)) })

    private fun receivedFile(index: Long): Path = database.receivedDirectory.resolve("$index.sst").also { path ->
        ReceivedFile(path).run {
            append(keys.map { Entry(it, valueOf(index)) })
            finish()
        }
    }

    private fun valueOf(index: Long) = Bytes.ofUtf8("$index")

    private fun numberIn(value: Bytes?): Long = checkNotNull(value).toByteArray().decodeToString().toLong()
}
