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
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.MAX_ANSWER_BYTES
import java.util.TreeMap
import java.util.concurrent.CompletableFuture

/** Sends each call to the range that holds its keys. [ranges] must cover all keys. */
internal class RangedStore(ranges: Map<KeyRange, KeyValueStore>) : KeyValueStore {

    private val parts = ranges.map { (range, store) -> Part(range, store) }.associateByTo(TreeMap()) { it.range.start }

    override fun get(key: Bytes, consistency: Consistency): CompletableFuture<Bytes?> = partOf(key).store.get(key, consistency)

    /** Asks all ranges at the same time. The answer ends before the first key that a range did not answer. */
    override fun getMany(keys: List<Bytes>, consistency: Consistency): CompletableFuture<List<Bytes?>> {
        require(keys.isNotEmpty()) { "a read needs at least one key" }
        val owned = keys.toList()
        val partOfEachKey = owned.map(::partOf)
        val firstPart = partOfEachKey.first()
        if (partOfEachKey.all { it === firstPart }) return firstPart.store.getMany(owned, consistency)

        val answers = owned.indices.groupBy(partOfEachKey::get).mapValues { (part, indexes) ->
            part.store.getMany(indexes.map(owned::get), consistency)
        }
        val result = CompletableFuture<List<Bytes?>>()
        CompletableFuture.allOf(*answers.values.toTypedArray()).whenComplete { _, _ ->
            val first = answers.getValue(firstPart)

            if (first.isCompletedExceptionally) {
                result.completeExceptionally(first.exceptionNow())
            } else {
                result.complete(completePrefix(partOfEachKey, answers))
            }
        }

        return result
    }

    /** The range ends the page at its last key and says where the next range starts. */
    override fun scan(scan: Scan, consistency: Consistency): CompletableFuture<ScanPage> = partOf(scan.start).store.scan(scan, consistency)

    override fun write(write: Write): CompletableFuture<WriteResult> {
        // The log keeps this write after the call returns, so it must not share the caller's lists.
        val owned = Write(write.mutations.toList(), write.conditions.toList())
        val keys = owned.mutations.map { it.key } + owned.conditions.map { it.key }
        val part = partOf(keys.min())
        val end = part.range.end
        if (end != null && keys.any { it >= end }) return CompletableFuture.failedFuture(StoreException.CrossesRanges(end))

        return part.store.write(owned)
    }

    /** Puts the values back in the order of the keys, up to about 1 MiB and to the first one that is missing. */
    private fun completePrefix(partOfEachKey: List<Part>, answers: Map<Part, CompletableFuture<List<Bytes?>>>): List<Bytes?> {
        val remaining = answers.mapValues { (_, answer) -> if (answer.isCompletedExceptionally) emptyList<Bytes?>().iterator() else answer.resultNow().iterator() }
        val values = mutableListOf<Bytes?>()
        var size = 0L

        for (part in partOfEachKey) {
            val ofPart = remaining.getValue(part)
            if (size >= MAX_ANSWER_BYTES || !ofPart.hasNext()) break

            val value = ofPart.next()
            values += value
            size += entrySize(Bytes.EMPTY, value)
        }

        return values
    }

    private fun partOf(key: Bytes): Part = parts.floorEntry(key).value

    private class Part(val range: KeyRange, val store: KeyValueStore)
}
