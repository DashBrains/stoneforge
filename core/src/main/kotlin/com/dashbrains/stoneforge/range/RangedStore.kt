package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.KeyValueStore
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.ScanPage
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.entrySize
import com.dashbrains.stoneforge.raft.CALL_TICKS
import com.dashbrains.stoneforge.raft.CallTime
import com.dashbrains.stoneforge.raft.PendingCalls
import com.dashbrains.stoneforge.raft.RangeStore
import com.dashbrains.stoneforge.raft.TICK_MILLIS
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.MAX_ANSWER_BYTES
import com.dashbrains.stoneforge.storage.OutsideRangeException
import com.dashbrains.stoneforge.storage.RangeLeftException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

private val TICK_NANOS = TimeUnit.MILLISECONDS.toNanos(TICK_MILLIS)

/**
 * Sends each call to the range that holds its keys. If a split moves a key while the call runs, the
 * call goes on in the range that then holds the key, with the time that is left.
 *
 * [rangeOf] returns the range that holds a key, or `null` while this node does not know it. What it says about
 * a range on other nodes can be out of date. The range then refuses the call, which [waiting] keeps
 * until [rangeOf] says something else.
 */
internal class RangedStore(
    private val nanoTime: () -> Long,
    private val waiting: PendingCalls,
    private val rangeOf: (Bytes) -> RangeStore?,
) : KeyValueStore {

    override fun get(key: Bytes, consistency: Consistency): CompletableFuture<Bytes?> =
        inRangeOf(key, deadline(consistency)) { range, time -> range.get(key, consistency, time) }

    /** Asks all ranges at the same time. The answer ends before the first key that a range did not answer. */
    override fun getMany(keys: List<Bytes>, consistency: Consistency): CompletableFuture<List<Bytes?>> {
        require(keys.isNotEmpty()) { "a read needs at least one key" }

        return getMany(keys.toList(), consistency, deadline(consistency))
    }

    private fun getMany(keys: List<Bytes>, consistency: Consistency, deadline: Long): CompletableFuture<List<Bytes?>> {
        val firstKey = keys.first()

        return inRangeOf(firstKey, deadline) { store, time ->
            val range = store.range

            when {
                keys.all { it in range } -> store.getMany(keys, consistency, time)
                firstKey !in range -> CompletableFuture.failedFuture(OutsideRangeException())
                else -> getManyFrom(range, keys, consistency, deadline)
            }
        }
    }

    /** Asks for the keys in the [first] range together, and for the others by the range that seems to hold them. */
    private fun getManyFrom(first: KeyRange, keys: List<Bytes>, consistency: Consistency, deadline: Long): CompletableFuture<List<Bytes?>> {
        val rangeIds = keys.map { key -> if (key in first) first.id else rangeOf(key)?.range?.id?.takeIf { it != first.id } }
        val answers = keys.indices.groupBy(rangeIds::get).mapValues { (_, indexes) ->
            getMany(indexes.map(keys::get), consistency, deadline)
        }
        val result = CompletableFuture<List<Bytes?>>()

        CompletableFuture.allOf(*answers.values.toTypedArray()).whenComplete { _, _ ->
            val firstAnswer = answers.getValue(rangeIds.first())
            if (firstAnswer.isCompletedExceptionally) {
                result.completeExceptionally(firstAnswer.exceptionNow())
            } else {
                result.complete(completePrefix(rangeIds, answers))
            }
        }

        return result
    }

    /** The range ends the page at its last key and says where the next range starts. */
    override fun scan(scan: Scan, consistency: Consistency): CompletableFuture<ScanPage> =
        inRangeOf(scan.start, deadline(consistency)) { range, time -> range.scan(scan, consistency, time) }

    override fun write(write: Write): CompletableFuture<WriteResult> {
        // The log keeps this write after the call returns, so it must not share the caller's lists.
        val owned = Write(write.mutations.toList(), write.conditions.toList())
        val keys = owned.keys
        val firstKey = keys.min()

        return inRangeOf(firstKey, deadline(Consistency.STRONG)) { store, time ->
            val range = store.range

            when {
                firstKey !in range -> CompletableFuture.failedFuture(OutsideRangeException())
                keys.all { it in range } -> store.write(owned, time)
                else -> CompletableFuture.failedFuture(StoreException.CrossesRanges(checkNotNull(range.end) { "the last range holds every key above its start" }))
            }
        }
    }

    override fun split(key: Bytes): CompletableFuture<Unit> {
        require(key != Bytes.EMPTY) { "a split needs a key that is not empty, because the first range starts there" }
        KeyRange.requireShort(key)

        return inRangeOf(key, deadline(Consistency.STRONG)) { store, time ->
            if (store.range.start == key) CompletableFuture.completedFuture(Unit) else store.split(key, time)
        }
    }

    /** A weak read that finds no leader still needs time to ask one more node. */
    private fun deadline(consistency: Consistency): Long {
        val ticks = if (consistency == Consistency.BEST_EFFORT) 2 * READ_ATTEMPT_TICKS + 1 else CALL_TICKS

        return nanoTime() + ticks * TICK_NANOS
    }

    private fun <T> inRangeOf(key: Bytes, deadline: Long, call: (RangeStore, CallTime) -> CompletableFuture<T>): CompletableFuture<T> =
        RangeCall(key, deadline, call).also { it.attempt(rangeOf(key)) }.result

    /** One call, which goes to the range of [key] and moves on when that range has lost the key or this node its replica. */
    private inner class RangeCall<T>(
        private val key: Bytes,
        private val deadline: Long,
        private val call: (RangeStore, CallTime) -> CompletableFuture<T>,
    ) {
        val result = CompletableFuture<T>()

        fun attempt(range: RangeStore?) {
            if (range == null) return waitForChange(refused = null)

            val time = remainingTime()
            if (time.ticksLeft == 0) {
                result.completeExceptionally(StoreException.Unavailable())
                return
            }
            // The range can move its end while it handles the call.
            val asked = range.range

            call(range, time).whenComplete { value, failure ->
                when (failure) {
                    null -> result.complete(value)
                    is OutsideRangeException -> waitForChange(refused = asked)
                    // The nodes that keep the range still give it the same bounds.
                    is RangeLeftException -> waitForChange(refused = null)
                    else -> result.completeExceptionally(failure)
                }
            }
        }

        private fun remainingTime(): CallTime {
            val nanos = (deadline - nanoTime()).coerceAtLeast(0)

            return CallTime(((nanos + TICK_NANOS - 1) / TICK_NANOS).toInt())
        }

        /** Asking a range again with the same bounds would only get the same answer. */
        private fun waitForChange(refused: KeyRange?) {
            val change = { rangeOf(key)?.takeIf { it.range != refused } }
            val next = change()
            if (next != null) return attempt(next)

            waiting.start(WaitForRange(remainingTime(), change)).whenComplete { range, failure ->
                if (failure == null) attempt(range) else result.completeExceptionally(failure)
            }
        }
    }

    private inner class WaitForRange(time: CallTime, private val change: () -> RangeStore?) : PendingCalls.RoutedCall<RangeStore>(waiting, time) {

        override fun begin() = onWait()

        override fun onWait() {
            change()?.let(::finish)
        }

        override fun giveUp() = fail(StoreException.Unavailable())
    }

    /** Puts the values back in the order of the keys, up to about 1 MiB and to the first one that is missing. */
    private fun completePrefix(rangeIds: List<Long?>, answers: Map<Long?, CompletableFuture<List<Bytes?>>>): List<Bytes?> {
        val remaining = answers.mapValues { (_, answer) -> if (answer.isCompletedExceptionally) emptyList<Bytes?>().iterator() else answer.resultNow().iterator() }
        val values = mutableListOf<Bytes?>()
        var size = 0L

        for (range in rangeIds) {
            val ofRange = remaining.getValue(range)
            if (size >= MAX_ANSWER_BYTES || !ofRange.hasNext()) break

            val value = ofRange.next()
            values += value
            size += entrySize(Bytes.EMPTY, value)
        }

        return values
    }
}
