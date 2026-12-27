package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.AutoSplit
import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.KeyGrouping
import com.dashbrains.stoneforge.entrySize
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeDatabase
import org.rocksdb.Range
import org.rocksdb.ReadOptions
import org.rocksdb.RocksIterator
import org.rocksdb.SizeApproximationFlag
import org.rocksdb.Slice

private const val STEP_BYTES = 1024 * 1024L

/** Stands for the end of all keys. A key above it would only be missing from an estimate. */
private val ALMOST_LAST_KEY = ByteArray(64) { -1 }

/** What an automatic split needs to know about the data of a range. */
internal class SplitData(private val database: NodeDatabase) {

    /** About how many bytes the range takes in memory and on the disk, where RocksDB compresses it. Reads no user data. */
    fun estimate(range: KeyRange): Long = database.read(range) {
        Slice(range.start.toByteArray()).use { start ->
            Slice(range.end?.toByteArray() ?: ALMOST_LAST_KEY).use { end ->
                database.rocks.getApproximateSizes(
                    database.userData, listOf(Range(start, end)),
                    SizeApproximationFlag.INCLUDE_MEMTABLES, SizeApproximationFlag.INCLUDE_FILES,
                ).single()
            }
        }
    }

    /**
     * Reads the range until it is clear where to cut it. It does so in steps, because a replacement of
     * the data has to wait for each. Returns `null` once [isWorthwhile] says so between two steps.
     *
     * Writes can land between the steps. The sizes are then slightly off, which does no harm.
     */
    fun findSplit(range: KeyRange, settings: AutoSplit, isWorthwhile: () -> Boolean): SplitChoice? {
        val search = SplitSearch(settings)
        // One group cannot be cut, so only its size matters. The rest of a large one need not be read.
        val isOneGroup = holdsOneGroup(range, settings.keyGrouping)
        var next: Bytes? = range.start
        while (next != null && !search.isDone && !(isOneGroup && search.choice == SplitChoice.NoPlace)) {
            if (!isWorthwhile()) return null
            next = addStep(range, next, search)
        }

        return search.choice
    }

    private fun holdsOneGroup(range: KeyRange, grouping: KeyGrouping): Boolean = iterate(range) { iterator ->
        iterator.seek(range.start.toByteArray())
        val first = iterator.keyIn(range) ?: return@iterate false

        val end = range.end?.toByteArray()
        if (end == null) iterator.seekToLast() else iterator.seekForPrev(end)
        // The end itself belongs to the next range.
        if (iterator.isValid && end != null && iterator.key().contentEquals(end)) iterator.prev()
        val last = iterator.keyIn(range) ?: return@iterate false

        grouping.startOf(first) == grouping.startOf(last)
    }

    /** Returns the key to go on with, or `null` at the end of the range. */
    private fun addStep(range: KeyRange, start: Bytes, search: SplitSearch): Bytes? = iterate(range) { iterator ->
        iterator.seek(start.toByteArray())
        var key = iterator.keyIn(range)
        var work = 0L

        while (key != null && work < STEP_BYTES && !search.isDone) {
            // Without room for the value, RocksDB returns only its size.
            val size = key.size.toLong() + iterator.value(ByteArray(0))
            search.add(key, size)
            work += entrySize(key, null) + size

            iterator.next()
            key = iterator.keyIn(range)
        }

        key
    }

    private fun <T> iterate(range: KeyRange, use: (RocksIterator) -> T): T = database.read(range) {
        ReadOptions().setFillCache(false).use { options -> database.rocks.newIterator(database.userData, options).use(use) }
    }

    private fun RocksIterator.keyIn(range: KeyRange): Bytes? {
        status()

        return if (isValid) Bytes.of(key()).takeIf { it in range } else null
    }
}
