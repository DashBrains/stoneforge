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
import com.dashbrains.stoneforge.raft.CallTime
import com.dashbrains.stoneforge.raft.RangeStore
import com.dashbrains.stoneforge.storage.MAX_ANSWER_BYTES
import com.dashbrains.stoneforge.storage.OutsideRangeException
import java.util.concurrent.CompletableFuture

/**
 * Sends each call to the range that holds its keys. If a split moves a key while the call runs, the
 * call goes on in the range that then holds the key, with the time that is left.
 *
 * [rangeOf] returns the range that holds a key. It may be behind for a moment, but it must know the
 * new range as soon as the old one gives up the key.
 */
internal class RangedStore(private val rangeOf: (Bytes) -> RangeStore) : KeyValueStore {

    override fun get(key: Bytes, consistency: Consistency): CompletableFuture<Bytes?> {
        val time = CallTime.of(consistency)

        return untilHeld { rangeOf(key).get(key, consistency, time) }
    }

    /** Asks all ranges at the same time. The answer ends before the first key that a range did not answer. */
    override fun getMany(keys: List<Bytes>, consistency: Consistency): CompletableFuture<List<Bytes?>> {
        require(keys.isNotEmpty()) { "a read needs at least one key" }

        return getMany(keys.toList(), consistency, CallTime.of(consistency))
    }

    private fun getMany(keys: List<Bytes>, consistency: Consistency, time: CallTime): CompletableFuture<List<Bytes?>> = untilHeld {
        val rangeOfEachKey = keys.map(rangeOf)
        val firstRange = rangeOfEachKey.first()

        if (rangeOfEachKey.all { it === firstRange }) {
            firstRange.getMany(keys, consistency, time)
        } else {
            getManyFrom(rangeOfEachKey, keys, consistency, time)
        }
    }

    private fun getManyFrom(
        rangeOfEachKey: List<RangeStore>,
        keys: List<Bytes>,
        consistency: Consistency,
        time: CallTime,
    ): CompletableFuture<List<Bytes?>> {
        val answers = keys.indices.groupBy(rangeOfEachKey::get).mapValues { (_, indexes) ->
            getMany(indexes.map(keys::get), consistency, time.copy())
        }
        val result = CompletableFuture<List<Bytes?>>()

        CompletableFuture.allOf(*answers.values.toTypedArray()).whenComplete { _, _ ->
            val first = answers.getValue(rangeOfEachKey.first())

            if (first.isCompletedExceptionally) {
                result.completeExceptionally(first.exceptionNow())
            } else {
                result.complete(completePrefix(rangeOfEachKey, answers))
            }
        }

        return result
    }

    /** The range ends the page at its last key and says where the next range starts. */
    override fun scan(scan: Scan, consistency: Consistency): CompletableFuture<ScanPage> {
        val time = CallTime.of(consistency)

        return untilHeld { rangeOf(scan.start).scan(scan, consistency, time) }
    }

    override fun write(write: Write): CompletableFuture<WriteResult> {
        // The log keeps this write after the call returns, so it must not share the caller's lists.
        val owned = Write(write.mutations.toList(), write.conditions.toList())
        val keys = owned.keys
        val firstKey = keys.min()
        val time = CallTime()

        return untilHeld {
            val store = rangeOf(firstKey)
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
        require(entrySize(key, null) <= Write.MAX_BYTES) { "a split key can hold up to ${Write.MAX_BYTES} bytes, got ${key.size}" }
        val time = CallTime()

        return untilHeld {
            val store = rangeOf(key)

            if (store.range.start == key) CompletableFuture.completedFuture(Unit) else store.split(key, time)
        }
    }

    /** Repeats [call], which looks up the range each time, while it fails because the range has lost a key. */
    private fun <T> untilHeld(call: () -> CompletableFuture<T>): CompletableFuture<T> {
        val result = CompletableFuture<T>()
        attempt(call, result)

        return result
    }

    private fun <T> attempt(call: () -> CompletableFuture<T>, result: CompletableFuture<T>) {
        call().whenComplete { value, failure ->
            when (failure) {
                null -> result.complete(value)
                is OutsideRangeException -> attempt(call, result)
                else -> result.completeExceptionally(failure)
            }
        }
    }

    /** Puts the values back in the order of the keys, up to about 1 MiB and to the first one that is missing. */
    private fun completePrefix(rangeOfEachKey: List<RangeStore>, answers: Map<RangeStore, CompletableFuture<List<Bytes?>>>): List<Bytes?> {
        val remaining = answers.mapValues { (_, answer) -> if (answer.isCompletedExceptionally) emptyList<Bytes?>().iterator() else answer.resultNow().iterator() }
        val values = mutableListOf<Bytes?>()
        var size = 0L

        for (range in rangeOfEachKey) {
            val ofRange = remaining.getValue(range)
            if (size >= MAX_ANSWER_BYTES || !ofRange.hasNext()) break

            val value = ofRange.next()
            values += value
            size += entrySize(Bytes.EMPTY, value)
        }

        return values
    }
}
