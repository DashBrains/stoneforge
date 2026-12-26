package com.dashbrains.stoneforge.client

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.client.proto.GetManyRequest
import com.dashbrains.stoneforge.client.proto.GetManyResponse
import com.google.common.util.concurrent.FutureCallback
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import io.grpc.Deadline
import io.grpc.Status
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

// In both three-connection benchmark runs, one slot gave the highest eventual read throughput at
// 100 and 1,000 clients. The median for one client stayed near 0.10 ms.
internal const val MAX_READ_BATCH_IN_FLIGHT = 1
internal const val MAX_READ_BATCH_KEYS = 1_024
internal const val MAX_READ_BATCH_KEY_BYTES = 4 * 1024 * 1024

internal fun readKeyPrefix(keys: List<Bytes>): List<Bytes> {
    require(keys.isNotEmpty()) { "a read needs at least one key" }

    var count = 1
    var bytes = keys.first().size

    while (count < minOf(keys.size, MAX_READ_BATCH_KEYS)) {
        val next = keys[count].size
        if (next > MAX_READ_BATCH_KEY_BYTES - bytes) break

        bytes += next
        count++
    }

    // A single large lookup was already allowed by the connection's message limit.
    return keys.subList(0, count).toList()
}

/** Groups waiting reads on one connection with one consistency. */
internal class ReadBatcher(
    private val consistency: Consistency,
    private val timer: ScheduledExecutorService,
    private val send: (GetManyRequest, Deadline) -> ListenableFuture<GetManyResponse>?,
) : AutoCloseable {

    private val lock = Any()
    private val waiting = ArrayDeque<Read>()
    private val running = mutableSetOf<Batch>()
    private var closed = false
    private var watchedDeadline: Deadline? = null
    private var expiration: ScheduledFuture<*>? = null

    // A future can already be done when its callback is attached.
    private val replies = MoreExecutors.newSequentialExecutor(MoreExecutors.directExecutor())

    fun read(keys: List<Bytes>, deadline: Deadline, alone: Boolean): ListenableFuture<List<Bytes?>> {
        val read = Read(keys, deadline, alone)
        val batch = synchronized(lock) {
            if (closed) return Futures.immediateFailedFuture(StoreException.Unavailable())

            waiting.addLast(read)
            val next = takeBatch()
            if (waiting.isNotEmpty()) watch(deadline)
            next
        }

        batch?.let(::dispatch)

        return read.result
    }

    override fun close() {
        val reads = synchronized(lock) {
            closed = true
            expiration?.cancel(false)
            val outstanding = waiting + running.flatMap { it.reads }
            waiting.clear()
            running.clear()
            outstanding
        }

        for (read in reads) read.result.setException(StoreException.Unavailable())
    }

    private fun takeBatch(): Batch? {
        if (waiting.isEmpty() || running.size >= MAX_READ_BATCH_IN_FLIGHT) return null

        val first = waiting.removeFirst()
        val reads = mutableListOf(first)
        var deadline = first.deadline

        if (!first.alone && !deadline.isExpired) {
            var bytes = first.keys.single().size

            while (reads.size < MAX_READ_BATCH_KEYS && waiting.isNotEmpty()) {
                val next = waiting.first()
                if (next.alone || next.deadline.isExpired) break

                val size = next.keys.single().size
                if (size > MAX_READ_BATCH_KEY_BYTES - bytes) break

                reads += waiting.removeFirst()
                bytes += size
                deadline = deadline.minimum(next.deadline)
            }
        }

        val batch = Batch(reads, deadline)
        running += batch

        return batch
    }

    private fun dispatch(batch: Batch) {
        if (batch.deadline.isExpired) {
            replies.execute { finish(batch, null, deadlineExceeded()) }
            return
        }

        val keys = if (batch.reads.size == 1) batch.reads.single().keys else batch.reads.map { it.keys.single() }
        val request = StoreProtocol.getManyRequest(keys, consistency)
        val call = send(request, batch.deadline) ?: Futures.immediateFailedFuture(Status.UNAVAILABLE.asException())

        Futures.addCallback(
            call,
            object : FutureCallback<GetManyResponse> {
                override fun onSuccess(response: GetManyResponse) {
                    when {
                        response.hasFailure() -> finish(batch, null, StoreProtocol.exception(response.failure))
                        response.valuesCount !in 1..keys.size ->
                            finish(batch, null, Status.INTERNAL.withDescription("invalid read answer length").asException())
                        else -> finish(batch, StoreProtocol.values(response), null)
                    }
                }

                override fun onFailure(cause: Throwable) = finish(batch, null, cause)
            },
            replies,
        )
    }

    private fun finish(batch: Batch, values: List<Bytes?>?, failure: Throwable?) {
        val answered = when {
            values == null -> 0
            batch.reads.size == 1 -> 1
            else -> values.size
        }

        val next = synchronized(lock) {
            if (!running.remove(batch)) return

            if (values != null) {
                for (index in batch.reads.lastIndex downTo answered) {
                    val read = batch.reads[index]
                    waiting.addFirst(read)
                    watch(read.deadline)
                }
            }

            takeBatch()
        }

        next?.let(::dispatch)

        if (failure != null) {
            for (read in batch.reads) read.result.setException(failure)
            return
        }

        val answer = checkNotNull(values)
        if (batch.reads.size == 1) {
            batch.reads.single().result.set(answer)
            return
        }

        for (index in 0 until answered) batch.reads[index].result.set(listOf(answer[index]))
    }

    private fun watch(deadline: Deadline) {
        val previous = watchedDeadline
        if (previous != null && !deadline.isBefore(previous)) return

        expiration?.cancel(false)
        watchedDeadline = deadline
        expiration = timer.schedule({ expire(deadline) }, deadline.timeRemaining(TimeUnit.NANOSECONDS), TimeUnit.NANOSECONDS)
    }

    private fun expire(deadline: Deadline) {
        val expired = synchronized(lock) {
            if (closed || watchedDeadline !== deadline) return

            watchedDeadline = null
            expiration = null
            val elapsed = mutableListOf<Read>()
            var earliest: Deadline? = null
            val reads = waiting.iterator()

            while (reads.hasNext()) {
                val read = reads.next()
                if (read.deadline.isExpired) {
                    elapsed += read
                    reads.remove()
                } else {
                    earliest = earliest?.minimum(read.deadline) ?: read.deadline
                }
            }

            earliest?.let(::watch)
            elapsed
        }

        for (read in expired) read.result.setException(deadlineExceeded())
    }

    private fun deadlineExceeded() = Status.DEADLINE_EXCEEDED.asException()

    private class Read(val keys: List<Bytes>, val deadline: Deadline, val alone: Boolean) {
        val result: SettableFuture<List<Bytes?>> = SettableFuture.create()
    }

    private class Batch(val reads: List<Read>, val deadline: Deadline)
}
