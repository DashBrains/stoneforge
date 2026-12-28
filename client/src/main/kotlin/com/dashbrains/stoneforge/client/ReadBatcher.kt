package com.dashbrains.stoneforge.client

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.StoreException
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

internal const val MAX_READ_BATCH_KEYS = 1_024
internal const val MAX_READ_BATCH_KEY_BYTES = 4 * 1024 * 1024

/** Overlap network round trips while giving reads under load a chance to travel together. */
private const val MAX_RUNNING_BATCHES = 4

/** The first of these [keys] that fit in one request, and at least one. */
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

/**
 * Groups reads of single keys on one connection with one consistency.
 *
 * A read leaves at once while fewer than [MAX_RUNNING_BATCHES] batches run. Later reads wait for one
 * of them to end and then leave together.
 *
 * [send] returns the values of a prefix of the keys, or `null` while there is no connection.
 */
internal class ReadBatcher(
    private val timer: ScheduledExecutorService,
    private val send: (keys: List<Bytes>, deadline: Deadline) -> ListenableFuture<List<Bytes?>>?,
) : AutoCloseable {

    private val lock = Any()
    private val waiting = ArrayDeque<Read>()

    /** The parts of a batch whose answer ended early can bring this above [MAX_RUNNING_BATCHES]. */
    private val running = mutableSetOf<Batch>()
    private var closed = false
    private var watchedDeadline: Deadline? = null
    private var expiration: ScheduledFuture<*>? = null

    // A future can already be done when its callback is attached.
    private val replies = MoreExecutors.newSequentialExecutor(MoreExecutors.directExecutor())

    fun read(key: Bytes, deadline: Deadline): ListenableFuture<Bytes?> {
        val read = Read(key, deadline)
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
        if (waiting.isEmpty() || running.size >= MAX_RUNNING_BATCHES) return null

        val first = waiting.removeFirst()
        val reads = mutableListOf(first)

        if (!first.deadline.isExpired) {
            var bytes = first.key.size

            while (reads.size < MAX_READ_BATCH_KEYS && waiting.isNotEmpty()) {
                val next = waiting.first()
                if (next.deadline.isExpired || next.key.size > MAX_READ_BATCH_KEY_BYTES - bytes) break

                reads += waiting.removeFirst()
                bytes += next.key.size
            }
        }

        return Batch(reads).also(running::add)
    }

    private fun dispatch(batch: Batch) {
        val call = when {
            batch.deadline.isExpired -> Futures.immediateFailedFuture(deadlineExceeded())
            else -> send(batch.reads.map { it.key }, batch.deadline) ?: Futures.immediateFailedFuture(Status.UNAVAILABLE.asException())
        }

        Futures.addCallback(
            call,
            object : FutureCallback<List<Bytes?>> {
                override fun onSuccess(values: List<Bytes?>) = finish(batch, values)

                override fun onFailure(cause: Throwable) = fail(batch, cause)
            },
            replies,
        )
    }

    private fun finish(batch: Batch, values: List<Bytes?>) {
        // The values are large if they did not fit in one answer. Parts of the length that did fit
        // can travel together. One after another they would each cost a round trip.
        val parts = batch.reads.drop(values.size).chunked(values.size).map(::Batch)

        val next = synchronized(lock) {
            if (!running.remove(batch)) return

            running += parts
            parts + listOfNotNull(takeBatch())
        }

        next.forEach(::dispatch)
        for ((read, value) in batch.reads.zip(values)) read.result.set(value)
    }

    private fun fail(batch: Batch, cause: Throwable) {
        val next = synchronized(lock) {
            if (!running.remove(batch)) return

            takeBatch()
        }

        next?.let(::dispatch)
        for (read in batch.reads) read.result.setException(cause)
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

    private class Read(val key: Bytes, val deadline: Deadline) {
        val result: SettableFuture<Bytes?> = SettableFuture.create()
    }

    private class Batch(val reads: List<Read>) {
        val deadline: Deadline = reads.map { it.deadline }.reduce(Deadline::minimum)
    }
}
