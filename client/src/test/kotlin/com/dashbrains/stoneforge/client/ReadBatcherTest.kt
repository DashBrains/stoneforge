package com.dashbrains.stoneforge.client

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.client.proto.GetManyRequest
import com.dashbrains.stoneforge.client.proto.GetManyResponse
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
    private val batcher = ReadBatcher(Consistency.EVENTUAL, timer) { message, deadline ->
        val request = Request(message, deadline)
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
        assertEquals(Consistency.EVENTUAL, StoreProtocol.consistency(request.message))
        request.answer(listOf(key))
        assertEquals(listOf(key), read.await())
    }

    @Test
    fun `pairs waiting reads with their values including duplicates absent and empty`() {
        val active = fillSlots()
        val absent = Bytes.ofUtf8("absent")
        val keys = listOf(key, Bytes.EMPTY, absent, key)
        val values = listOf(key, Bytes.EMPTY, null, key)
        val queued = keys.map { read(it) }

        assertNull(sent.poll())
        active.first().answer(listOf(null))
        val batch = takeRequest()
        assertEquals(keys, batch.keys)
        batch.answer(values)

        assertEquals(values, queued.map { it.await().single() })
    }

    @Test
    fun `puts unanswered reads in front of newer reads`() {
        val active = fillSlots()
        val keys = (0..3).map { Bytes.ofUtf8("key $it") }
        val reads = keys.take(3).map { read(it) }
        active.first().answer(listOf(null))
        val batch = takeRequest()

        val later = read(keys.last())
        batch.answer(listOf(keys.first()))
        val followUp = takeRequest()

        assertEquals(keys.drop(1), followUp.keys)
        followUp.answer(keys.drop(1))
        assertEquals(keys, (reads + later).map { it.await().single() })
    }

    @Test
    fun `a failed request frees a slot and fails all of its reads`() {
        val active = fillSlots()
        val reads = List(3) { read(key) }
        active.first().answer(listOf(null))
        val request = takeRequest()
        val later = read(key)

        val failure = Status.UNAVAILABLE.asException()
        request.answer.setException(failure)
        val next = takeRequest()
        next.answer(listOf(key))

        for (read in reads) assertSame(failure, failed(read))
        assertEquals(listOf(key), later.await())
    }

    @Test
    fun `expires a queued attempt while all requests are still running`() {
        val active = fillSlots()
        val waiting = read(key, Deadline.after(500, TimeUnit.MILLISECONDS))

        assertEquals(Status.Code.DEADLINE_EXCEEDED, Status.fromThrowable(failed(waiting)).code)
        assertNull(sent.poll())

        active.first().answer(listOf(null))
        assertNull(sent.poll())
        val later = read(key)
        takeRequest().answer(listOf(key))
        assertEquals(listOf(key), later.await())
    }

    @Test
    fun `a batch keeps the deadline of its oldest read`() {
        val active = fillSlots()
        val oldest = deadline(25)
        val newest = deadline(30)
        read(key, oldest)
        read(Bytes.EMPTY, newest)

        active.first().answer(listOf(null))
        val batch = takeRequest()

        assertEquals(listOf(key, Bytes.EMPTY), batch.keys)
        assertSame(oldest, batch.deadline)
    }

    @Test
    fun `sends a read with less time left on its own`() {
        val active = fillSlots()
        val short = deadline(15)
        val normal = deadline(25)
        read(key, short, alone = true)
        read(Bytes.EMPTY, normal)
        read(key, deadline())

        active.first().answer(listOf(null))
        val solo = takeRequest()
        assertEquals(listOf(key), solo.keys)
        assertSame(short, solo.deadline)
        solo.answer(listOf(null))

        val group = takeRequest()
        assertEquals(listOf(Bytes.EMPTY, key), group.keys)
        assertSame(normal, group.deadline)
    }

    @Test
    fun `limits the number of keys in one request`() {
        val active = fillSlots()
        repeat(MAX_READ_BATCH_KEYS + 1) { read(key) }

        active.first().answer(listOf(null))
        val full = takeRequest()
        assertEquals(MAX_READ_BATCH_KEYS, full.message.keysCount)
        full.answer(List(MAX_READ_BATCH_KEYS) { null })
        assertEquals(listOf(key), takeRequest().keys)
    }

    @Test
    fun `limits the total key bytes in one request`() {
        val active = fillSlots()
        val large = Bytes.of(ByteArray(MAX_READ_BATCH_KEY_BYTES / 2))
        val keys = listOf(large, large, key)
        keys.forEach { read(it) }

        active.first().answer(listOf(null))
        val full = takeRequest()
        assertEquals(keys.take(2), full.keys)
        assertEquals(keys.take(2), readKeyPrefix(keys))
        full.answer(listOf(null, null))
        assertEquals(listOf(key), takeRequest().keys)
    }

    @Test
    fun `close fails queued and running reads and refuses new ones`() {
        val running = List(MAX_READ_BATCH_IN_FLIGHT) { read(key) }
        val queued = read(key)

        batcher.close()

        for (read in running + queued) assertIs<StoreException.Unavailable>(failed(read))
        assertIs<StoreException.Unavailable>(failed(read(key)))
    }

    private fun fillSlots() = List(MAX_READ_BATCH_IN_FLIGHT) {
        read(key)
        takeRequest()
    }

    private fun takeRequest(): Request = assertNotNull(sent.poll(10, TimeUnit.SECONDS), "no request was sent")

    private fun read(key: Bytes, deadline: Deadline = deadline(), alone: Boolean = false) =
        batcher.read(listOf(key), deadline, alone)

    private fun deadline(seconds: Long = 30) = Deadline.after(seconds, TimeUnit.SECONDS)

    private fun <T> ListenableFuture<T>.await(): T = get(10, TimeUnit.SECONDS)

    private fun failed(read: ListenableFuture<*>): Throwable? =
        assertFailsWith<ExecutionException> { read.await() }.cause

    private class Request(val message: GetManyRequest, val deadline: Deadline) {
        val answer: SettableFuture<GetManyResponse> = SettableFuture.create()
        val keys: List<Bytes> get() = StoreProtocol.keys(message)

        fun answer(values: List<Bytes?>) {
            answer.set(StoreProtocol.getManyResponse(values))
        }
    }
}
