package com.dashbrains.stoneforge.client

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.StoreException
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import io.grpc.Deadline
import io.grpc.Status
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

class ReadBatcherTest {

    private val timer = Executors.newSingleThreadScheduledExecutor()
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
        val active = occupy()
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
        val active = occupy()
        val keys = (0..6).map { Bytes.ofUtf8("key $it") }
        val reads = keys.map { read(it) }
        active.answer(listOf(null))

        takeRequest().answer(keys.take(2))
        val parts = List(3) { takeRequest() }
        val later = read(key)

        assertEquals(listOf(keys.subList(2, 4), keys.subList(4, 6), keys.subList(6, 7)), parts.map { it.keys })
        for (part in parts.reversed()) {
            assertNull(sent.poll())
            part.answer(part.keys)
        }
        assertEquals(keys, reads.map { it.await() })
        takeRequest().answer(listOf(key))
        assertEquals(key, later.await())
    }

    @Test
    fun `a failed request lets the next one leave and fails all of its reads`() {
        val active = occupy()
        val reads = List(3) { read(key) }
        active.answer(listOf(null))
        val request = takeRequest()
        val later = read(key)

        val failure = Status.UNAVAILABLE.asException()
        request.answer.setException(failure)
        val next = takeRequest()
        next.answer(listOf(key))

        for (read in reads) assertSame(failure, failed(read))
        assertEquals(key, later.await())
    }

    @Test
    fun `expires a queued attempt while another request is still running`() {
        val active = occupy()
        val waiting = read(key, Deadline.after(500, TimeUnit.MILLISECONDS))

        assertEquals(Status.Code.DEADLINE_EXCEEDED, Status.fromThrowable(failed(waiting)).code)
        assertNull(sent.poll())

        active.answer(listOf(null))
        assertNull(sent.poll())
        val later = read(key)
        takeRequest().answer(listOf(key))
        assertEquals(key, later.await())
    }

    @Test
    fun `a batch keeps the deadline of its oldest read`() {
        val active = occupy()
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
        val active = occupy()
        repeat(MAX_READ_BATCH_KEYS + 1) { read(key) }

        active.answer(listOf(null))
        val full = takeRequest()
        assertEquals(MAX_READ_BATCH_KEYS, full.keys.size)
        full.answer(List(MAX_READ_BATCH_KEYS) { null })
        assertEquals(listOf(key), takeRequest().keys)
    }

    @Test
    fun `limits the total key bytes in one request`() {
        val active = occupy()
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
        val running = read(key)
        val queued = read(key)

        batcher.close()

        for (read in listOf(running, queued)) assertIs<StoreException.Unavailable>(failed(read))
        assertIs<StoreException.Unavailable>(failed(read(key)))
    }

    /** The request that later reads wait for. */
    private fun occupy(): Request {
        read(key)

        return takeRequest()
    }

    private fun takeRequest(): Request = assertNotNull(sent.poll(10, TimeUnit.SECONDS), "no request was sent")

    private fun read(key: Bytes, deadline: Deadline = deadline()) = batcher.read(key, deadline)

    private fun deadline(seconds: Long = 30) = Deadline.after(seconds, TimeUnit.SECONDS)

    private fun <T> ListenableFuture<T>.await(): T = get(10, TimeUnit.SECONDS)

    private fun failed(read: ListenableFuture<*>): Throwable? =
        assertFailsWith<ExecutionException> { read.await() }.cause

    private class Request(val keys: List<Bytes>, val deadline: Deadline) {
        val answer: SettableFuture<List<Bytes?>> = SettableFuture.create()

        fun answer(values: List<Bytes?>) {
            answer.set(values)
        }
    }
}
