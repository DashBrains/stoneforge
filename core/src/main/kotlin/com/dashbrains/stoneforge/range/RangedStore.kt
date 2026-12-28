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
import java.time.Clock
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException

/** Sends calls to the ranges that hold their keys, including after a split moves a key. */
internal class RangedStore(
    private val clock: Clock,
    private val waiting: PendingCalls,
    private val rangeOf: (Bytes) -> RangeStore?,
) : KeyValueStore {

    override fun get(key: Bytes, consistency: Consistency): CompletableFuture<Bytes?> =
        untilHeld(listOf(key), deadline(consistency)) { ranges, time ->
            checkNotNull(ranges.single()).store.get(key, consistency, time)
        }

    /** Asks all ranges at the same time. The answer ends before the first key that a range did not answer. */
    override fun getMany(keys: List<Bytes>, consistency: Consistency): CompletableFuture<List<Bytes?>> {
        require(keys.isNotEmpty()) { "a read needs at least one key" }

        return getMany(keys.toList(), consistency, deadline(consistency))
    }

    private fun getMany(keys: List<Bytes>, consistency: Consistency, deadline: Long): CompletableFuture<List<Bytes?>> =
        untilHeld(keys, deadline) { ranges, time ->
            val ids = ranges.map { it?.bounds?.id }
            val first = ranges.first()
            if (first != null && ids.all { it == first.bounds.id }) {
                first.store.getMany(keys, consistency, time)
            } else {
                getManyFrom(ids, keys, consistency, deadline)
            }
        }

    private fun getManyFrom(
        rangeIds: List<Long?>,
        keys: List<Bytes>,
        consistency: Consistency,
        deadline: Long,
    ): CompletableFuture<List<Bytes?>> {
        val answers = keys.indices.groupBy(rangeIds::get).mapValues { (_, indexes) ->
            getMany(indexes.map(keys::get), consistency, deadline)
        }
        val result = CompletableFuture<List<Bytes?>>()

        CompletableFuture.allOf(*answers.values.toTypedArray()).whenComplete { _, _ ->
            val first = answers.getValue(rangeIds.first())
            if (first.isCompletedExceptionally) {
                result.completeExceptionally(first.exceptionNow())
            } else {
                result.complete(completePrefix(rangeIds, answers))
            }
        }

        return result
    }

    /** The range ends the page at its last key and says where the next range starts. */
    override fun scan(scan: Scan, consistency: Consistency): CompletableFuture<ScanPage> =
        untilHeld(listOf(scan.start), deadline(consistency)) { ranges, time ->
            checkNotNull(ranges.single()).store.scan(scan, consistency, time)
        }

    override fun write(write: Write): CompletableFuture<WriteResult> {
        // The log keeps this write after the call returns, so it must not share the caller's lists.
        val owned = Write(write.mutations.toList(), write.conditions.toList())
        val keys = owned.keys
        val firstKey = keys.min()

        return untilHeld(listOf(firstKey), deadline()) { ranges, time ->
            val selected = checkNotNull(ranges.single())
            val range = selected.bounds

            when {
                firstKey !in range -> CompletableFuture.failedFuture(OutsideRangeException())
                keys.all { it in range } -> selected.store.write(owned, time)
                else -> CompletableFuture.failedFuture(StoreException.CrossesRanges(checkNotNull(range.end) { "the last range holds every key above its start" }))
            }
        }
    }

    override fun split(key: Bytes): CompletableFuture<Unit> {
        require(key != Bytes.EMPTY) { "a split needs a key that is not empty, because the first range starts there" }
        KeyRange.requireShort(key)

        return untilHeld(listOf(key), deadline()) { ranges, time ->
            val selected = checkNotNull(ranges.single())

            if (selected.bounds.start == key) CompletableFuture.completedFuture(Unit) else selected.store.split(key, time)
        }
    }

    private fun deadline(consistency: Consistency = Consistency.STRONG): Long {
        val ticks = if (consistency == Consistency.BEST_EFFORT) 2 * READ_ATTEMPT_TICKS + 1 else CALL_TICKS

        return clock.millis() + ticks * TICK_MILLIS
    }

    private fun remaining(deadline: Long): CallTime {
        val millis = (deadline - clock.millis()).coerceAtLeast(0)

        return CallTime(((millis + TICK_MILLIS - 1) / TICK_MILLIS).toInt())
    }

    /** Once a range has refused a moved key, wait for a new placement before sending any request. */
    private fun <T> untilHeld(
        keys: List<Bytes>,
        deadline: Long,
        call: (List<Selection?>, CallTime) -> CompletableFuture<T>,
    ): CompletableFuture<T> {
        val result = CompletableFuture<T>()

        fun lookup() = keys.map { key -> rangeOf(key)?.let { Selection(it, it.range) } }

        fun attempt(ranges: List<Selection?>) {
            val time = remaining(deadline)
            if (time.ticksLeft == 0) {
                result.completeExceptionally(StoreException.Unavailable())
                return
            }

            fun waitForChange(previous: List<KeyRange?>?) {
                val lookupChanged = {
                    val current = lookup()
                    current.takeIf { it.any { item -> item != null } && it.map { item -> item?.bounds } != previous }
                }
                val available = lookupChanged()
                if (available != null) {
                    attempt(available)
                    return
                }
                waiting.start(WaitForPlacement(remaining(deadline), lookupChanged)).whenComplete { next, failure ->
                    if (failure == null) attempt(next) else result.completeExceptionally(failure)
                }
            }

            if (ranges.all { it == null }) {
                waitForChange(null)
                return
            }

            call(ranges, time).whenComplete { value, exception ->
                when (val failure = (exception as? CompletionException)?.cause ?: exception) {
                    null -> result.complete(value)
                    is OutsideRangeException -> waitForChange(ranges.map { it?.bounds })
                    else -> result.completeExceptionally(failure)
                }
            }
        }

        attempt(lookup())

        return result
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

    private class Selection(val store: RangeStore, val bounds: KeyRange)

    private inner class WaitForPlacement(time: CallTime, private val lookup: () -> List<Selection?>?) :
        PendingCalls.RoutedCall<List<Selection?>>(waiting, time) {

        override fun begin() = onWait()

        override fun onWait() {
            lookup()?.let(::finish)
        }

        override fun giveUp() = fail(StoreException.Unavailable())
    }
}
