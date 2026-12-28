package com.dashbrains.stoneforge.client

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.StoreException
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import io.grpc.Deadline
import io.grpc.Status
import java.util.concurrent.ExecutionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

class ReadBatcherTest {

    private val ticker = TestTicker()
    private val timer = object : ScheduledThreadPoolExecutor(1) {
        // Run deadline watches explicitly so expiry has no dependency on the machine's clock.
        override fun schedule(command: Runnable, delay: Long, unit: TimeUnit) = super.schedule(command, 1, TimeUnit.DAYS)
    }.apply { removeOnCancelPolicy = true }
    private val sent = LinkedBlockingQueue<Request>()
    private val batcher = ReadBatcher(timer) { keys, deadline ->
        val request = Request(keys, deadline)
        sent.add(request)
        request.answer
    }
    private val key = Bytes.ofUtf8("key")

    @AfterTest
    fun close() {
        batcher.close()
        timer.shutdownNow()
    }

    @Test
    fun `sends a single read without waiting for another read`() {
        val read = read(key)
        val request = assertNotNull(sent.poll())

        assertEquals(listOf(key), request.keys)
        request.answer(listOf(key))
        assertEquals(key, read.await())
    }

    @Test
    fun `pairs waiting reads with their values including duplicates absent and empty`() {
        val active = fillSlots().first()
        val absent = Bytes.ofUtf8("absent")
        val keys = listOf(key, Bytes.EMPTY, absent, key)
        val values = listOf(key, Bytes.EMPTY, null, key)
        val queued = keys.map { read(it) }

        assertNull(sent.poll())
        active.answer(listOf(null))
        val batch = takeRequest()
        assertEquals(keys, batch.keys)
        batch.answer(values)

        assertEquals(values, queued.map { it.await() })
    }

    @Test
    fun `asks for the rest of large values in several requests at once`() {
        val active = fillSlots()
        val keys = (0..6).map { Bytes.ofUtf8("key $it") }
        val reads = keys.map { read(it) }
        active.first().answer(listOf(null))

        takeRequest().answer(keys.take(2))
        val parts = List(3) { takeRequest() }
        assertEquals(listOf(keys.subList(2, 4), keys.subList(4, 6), keys.subList(6, 7)), parts.map { it.keys })

        val later = read(key)
        parts.take(2).forEach { it.answer(it.keys) }
        assertNull(sent.poll(), "a new read left while four batches were running")

        parts.last().answer(parts.last().keys)
        takeRequest().answer(listOf(key))
        assertEquals(keys + key, (reads + later).map { it.await() })
    }

    @Test
    fun `a failed batch frees a slot and leaves the other batches running`() {
        val independent = read(Bytes.EMPTY)
        val other = takeRequest()
        val active = List(3) { sendSingle() }
        val reads = List(3) { read(key) }
        active.first().answer(listOf(null))
        val request = takeRequest()
        val later = read(key)
        assertNull(sent.poll())

        val failure = Status.UNAVAILABLE.asException()
        request.answer.setException(failure)
        val next = takeRequest()
        next.answer(listOf(key))

        for (read in reads) assertSame(failure, failed(read))
        assertEquals(key, later.await())
        assertFalse(independent.isDone)
        other.answer(listOf(Bytes.EMPTY))
        assertEquals(Bytes.EMPTY, independent.await())
    }

    @Test
    fun `expires a queued attempt while all four batches are still running`() {
        val active = fillSlots()
        val waiting = read(key, deadline(1))
        expireAfterOneSecond()

        assertEquals(Status.Code.DEADLINE_EXCEEDED, Status.fromThrowable(failed(waiting)).code)
        assertNull(sent.poll())

        active.last().answer(listOf(null))
        assertNull(sent.poll())
        val later = read(key)
        takeRequest().answer(listOf(key))
        assertEquals(key, later.await())
    }

    @Test
    fun `an expired read does not hold up the reads behind it`() {
        val active = fillSlots()
        val expired = read(key, deadline(1))
        val next = read(Bytes.EMPTY)

        // The slot becomes free before the timer that watches the deadline has run.
        ticker.nanos += TimeUnit.SECONDS.toNanos(1)
        active.first().answer(listOf(null))
        val request = takeRequest()

        assertEquals(Status.Code.DEADLINE_EXCEEDED, Status.fromThrowable(failed(expired)).code)
        assertEquals(listOf(Bytes.EMPTY), request.keys)
        request.answer(listOf(key))
        assertEquals(key, next.await())
    }

    @Test
    fun `a batch keeps the deadline of its oldest read`() {
        val active = fillSlots().first()
        val oldest = deadline(25)
        val newest = deadline(30)
        read(key, oldest)
        read(Bytes.EMPTY, newest)

        active.answer(listOf(null))
        val batch = takeRequest()

        assertEquals(listOf(key, Bytes.EMPTY), batch.keys)
        assertSame(oldest, batch.deadline)
    }

    @Test
    fun `limits the number of keys in one request`() {
        val active = fillSlots().first()
        repeat(MAX_READ_BATCH_KEYS + 1) { read(key) }

        active.answer(listOf(null))
        val full = takeRequest()
        assertEquals(MAX_READ_BATCH_KEYS, full.keys.size)
        full.answer(List(MAX_READ_BATCH_KEYS) { null })
        assertEquals(listOf(key), takeRequest().keys)
    }

    @Test
    fun `limits the total key bytes in one request`() {
        val active = fillSlots().first()
        val large = Bytes.of(ByteArray(MAX_READ_BATCH_KEY_BYTES / 2))
        val keys = listOf(large, large, key)
        keys.forEach { read(it) }

        active.answer(listOf(null))
        val full = takeRequest()
        assertEquals(keys.take(2), full.keys)
        assertEquals(keys.take(2), readKeyPrefix(keys))
        full.answer(listOf(null, null))
        assertEquals(listOf(key), takeRequest().keys)
    }

    @Test
    fun `close fails queued and running reads and refuses new ones`() {
        val running = List(4) { read(key) }
        val active = List(4) { takeRequest() }
        val partial = List(3) { read(key) }
        active.first().answer(listOf(null))
        takeRequest().answer(listOf(key))
        val parts = List(2) { takeRequest() }
        val queued = read(key)

        batcher.close()
        active.drop(1).forEach { it.answer(listOf(key)) }
        parts.forEach { it.answer.setException(Status.UNAVAILABLE.asException()) }

        assertEquals(key, partial.first().await())
        for (read in running.drop(1) + partial.drop(1) + queued) assertIs<StoreException.Unavailable>(failed(read))
        assertIs<StoreException.Unavailable>(failed(read(key)))
        assertNull(sent.poll())
    }

    private fun fillSlots(): List<Request> = List(4) { sendSingle() }

    private fun sendSingle(): Request {
        read(key)

        return takeRequest()
    }

    private fun takeRequest(): Request = assertNotNull(sent.poll(10, TimeUnit.SECONDS), "no request was sent")

    private fun read(key: Bytes, deadline: Deadline = deadline()) = batcher.read(key, deadline)

    private fun deadline(seconds: Long = 30) = Deadline.after(seconds, TimeUnit.SECONDS, ticker)

    private fun expireAfterOneSecond() {
        ticker.nanos += TimeUnit.SECONDS.toNanos(1)
        val watch = timer.queue.element()
        timer.queue.remove(watch)
        watch.run()
    }

    private fun <T> ListenableFuture<T>.await(): T = get(10, TimeUnit.SECONDS)

    private fun failed(read: ListenableFuture<*>): Throwable? =
        assertFailsWith<ExecutionException> { read.await() }.cause

    private class TestTicker : Deadline.Ticker() {
        var nanos = 0L

        override fun nanoTime() = nanos
    }

    private class Request(val keys: List<Bytes>, val deadline: Deadline) {
        val answer: SettableFuture<List<Bytes?>> = SettableFuture.create()

        fun answer(values: List<Bytes?>) {
            answer.set(values)
        }
    }
}
