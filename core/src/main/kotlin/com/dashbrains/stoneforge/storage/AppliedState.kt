package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Condition
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.ScanPage
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.entrySize
import org.rocksdb.IngestExternalFileOptions
import org.rocksdb.ReadOptions
import org.rocksdb.WriteBatch
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.name

/** An answer with values ends with the one that brings it to this size. */
internal const val MAX_ANSWER_BYTES = 1024 * 1024

/**
 * The data of a range that a split created counts as the result of the entries up to this one. It is
 * the same on every node, and above 0, where the log of an empty range starts.
 */
internal const val FIRST_SPLIT_INDEX = 1L

/**
 * The data of one range, produced by applying the replicated log of that range in order. It
 * never touches a key outside the range.
 *
 * The index of the last applied entry is written in the same batch as its changes. After a
 * crash the data and the index therefore agree, and replay can skip what is already there.
 *
 * One thread applies entries and replaces the data. Any thread may call [get], [getMany] and [scan].
 * They fail with [OutsideRangeException] if the range does not hold a key.
 */
internal class AppliedState(
    private val database: NodeDatabase,
    range: KeyRange,
    /** Gets the ranges that take over keys of this one. Calls for these keys can come as soon as it returns, and no read of this range runs meanwhile. */
    private val onRangesAdded: (List<KeyRange>) -> Unit = {},
    /** Runs on the thread that changes the data, after each write that had an effect and after each replacement. */
    private val onDataChanged: (AppliedState) -> Unit = {},
) {

    private val data = database.dataOf(range)

    /** Its end changes only while no read runs, and after [onRangesAdded]. Whoever sees the new end therefore also finds the new ranges. */
    @Volatile
    var range: KeyRange = range
        private set

    /** Set by the first step of a replacement and cleared by the last. It changes only while no read runs. */
    private var isHalfReplaced = RangeList.isHalfReplaced(database, range)

    /** Moves forward only after the data of the entry can be read. */
    @Volatile
    var appliedIndex: Long = ReadOptions().use { readAppliedIndex(database, range, it) }
        private set

    /** Whether there is data that can be read. A node that became a member later has none at first. */
    val hasData: Boolean get() = appliedIndex != NO_DATA_INDEX && !isHalfReplaced

    /** Applies the entry at [index]. The caller must skip entries up to [appliedIndex]. */
    fun apply(index: Long, write: Write): WriteResult {
        check(write.keys.all { it in range }) { "a key lies outside range ${range.label}" }
        val failed = write.conditions.firstOrNull { !holds(it) }

        advanceTo(index) { batch ->
            if (failed == null) write.mutations.forEach { batch.add(it) }
        }
        if (failed == null) onDataChanged(this)

        return if (failed == null) WriteResult.Applied else WriteResult.ConditionFailed(failed.key)
    }

    /** Records that the entry at [index] is applied when it changes no data. */
    fun applyEmpty(index: Long) = advanceTo(index) {}

    /**
     * Applies the entry at [index], which cuts the range at [key]. The new range [newRangeId] takes
     * over the data from there on. [addRaftState] adds what its Raft group starts with. A crash leaves
     * either all of this on the disk or nothing.
     */
    fun split(index: Long, key: Bytes, newRangeId: Long, addRaftState: (WriteBatch, KeyRange) -> Unit) = database.exclusively(range) {
        check(key in range && key != range.start) { "a split needs a key inside range ${range.label}" }
        val upper = KeyRange(newRangeId, key, range.end)

        shrinkTo(index, range.copy(end = key), mapOf(upper to FIRST_SPLIT_INDEX), addRaftState)
    }

    fun get(key: Bytes): Bytes? = read { find(key) }

    /** Returns the values of the first [keys], and stops once they reach [maxBytes]. */
    fun getMany(keys: List<Bytes>, maxBytes: Int = MAX_ANSWER_BYTES): List<Bytes?> = read {
        val values = mutableListOf<Bytes?>()
        var size = 0L

        for (key in keys) {
            if (size >= maxBytes) break

            val value = find(key)
            values += value
            size += entrySize(Bytes.EMPTY, value)
        }

        values
    }

    fun scan(scan: Scan, maxBytes: Int = MAX_ANSWER_BYTES): ScanPage = read { readPage(scan, maxBytes) }

    /** The iterator shows the data as it was when it opened, so the page is one consistent view. */
    private fun readPage(scan: Scan, maxBytes: Int): ScanPage {
        requireOwn(scan.start)
        val nextRange = range.end?.takeIf { KeyRange.isBefore(it, scan.end) }
        val end = nextRange ?: scan.end
        val entries = mutableListOf<Entry>()
        var size = 0L

        database.rocks.newIterator(data).use { iterator ->
            iterator.seek(scan.start.toByteArray())

            while (iterator.isValid) {
                val key = Bytes.of(iterator.key())

                if (end != null && key >= end) break
                if (entries.size == scan.limit || size >= maxBytes) return ScanPage(entries, nextKey = key)

                val value = Bytes.of(iterator.value())
                entries += Entry(key, value)
                size += entrySize(key, value)
                iterator.next()
            }

            // An iterator also becomes invalid when a read fails.
            iterator.status()
        }

        return ScanPage(entries, nextKey = nextRange)
    }

    /**
     * Pins the current data up to [end] so that it can be sent to another node while new writes are
     * applied. If the range was cut before [end], the view goes on with the ranges after it, unless the
     * caller wants [onlyThisRange]. See [StateView.open] for when it is `null`.
     */
    fun openView(end: Bytes?, onlyThisRange: Boolean = false): StateView? = StateView.open(database, range, end, onlyThisRange)

    /**
     * Replaces all data of the range with [file], or with nothing if that is `null`, and moves to
     * [index]. Reads of other ranges continue meanwhile.
     *
     * If the range was cut on the other node, its data ends where the first of the [following] ranges
     * starts. This node then adds these ranges with their data, so that it never gives up a key
     * without a replacement. [addRaftState] adds what the Raft group of each starts with.
     *
     * A crash part way leaves a mixture behind, with the old index and the old end. The caller must
     * have stored durably that this has to run, and must run it again before it uses the data. If this
     * fails, all reads of the range fail until it has succeeded.
     */
    fun replaceWith(
        file: Path?,
        index: Long,
        following: List<ReceivedRange> = emptyList(),
        addRaftState: (WriteBatch, KeyRange) -> Unit = { _, _ -> },
    ) {
        database.exclusively(range) { replaceAndAdvance(file, index, following, addRaftState) }
        onDataChanged(this)
    }

    /**
     * Gives a range that has no data yet its first data, which is that of the range up to [end] on another node.
     * If the other node has cut the range, this one gives up the keys behind. It never had anything there.
     *
     * After a crash part way, the range still has no data, and the caller fetches it again.
     */
    fun fillWith(file: Path?, index: Long, end: Bytes?) {
        check(!hasData) { "range ${range.label} already has data" }

        database.exclusively(range) {
            replaceEntries(listOfNotNull(file))
            shrinkTo(index, range.copy(end = end))
            database.sync()
            isHalfReplaced = false
        }
        onDataChanged(this)
    }

    private fun replaceAndAdvance(file: Path?, index: Long, following: List<ReceivedRange>, addRaftState: (WriteBatch, KeyRange) -> Unit) {
        // This node may have applied some of the splits meanwhile. It then has these ranges already.
        val missed = following.filter { it.start in range }
        val ends = missed.drop(1).map { it.start } + range.end
        val added = missed.zip(ends) { received, end -> KeyRange(received.id, received.start, end) to received.appliedIndex }.toMap()
        replaceEntries(listOfNotNull(file) + missed.mapNotNull { it.fileName }.map(database.receivedDirectory::resolve))

        shrinkTo(index, range.copy(end = missed.firstOrNull()?.start ?: range.end), added, addRaftState)
        database.sync()
        isHalfReplaced = false
    }

    /** The part of [replaceWith] that a crash can interrupt or leave without its new index. */
    fun replaceEntries(files: List<Path>) = database.exclusively(range) {
        isHalfReplaced = true

        deleteAll()
        // The files become durable by themselves, so the note that the data is half replaced must be durable before.
        database.sync()
        if (files.isNotEmpty()) ingest(files)
    }

    private fun deleteAll() {
        val start = range.start.toByteArray()
        val end = range.end?.toByteArray()

        WriteBatch().use { batch ->
            RangeList.put(batch, database, range, isHalfReplaced = true)

            if (end != null) {
                batch.deleteRange(data, start, end)
            } else {
                lastKey()?.let { lastKey ->
                    batch.deleteRange(data, start, lastKey)
                    batch.delete(data, lastKey)
                }
            }

            database.write(batch)
        }
    }

    /** The last key of the store, or `null` if it lies before this range. */
    private fun lastKey(): ByteArray? = database.rocks.newIterator(data).use { iterator ->
        iterator.seekToLast()
        iterator.status()

        if (iterator.isValid) iterator.key().takeIf { Bytes.of(it) in range } else null
    }

    /** Hands RocksDB a second link to each file, because it takes the files away and a crash may need them again. */
    private fun ingest(files: List<Path>) {
        val links = files.map { it.resolveSibling("${it.name}.ingest") }
        links.forEach(Files::deleteIfExists)
        links.zip(files).forEach { (link, file) -> Files.createLink(link, file) }

        IngestExternalFileOptions().setMoveFiles(true).use { options ->
            database.rocks.ingestExternalFile(data, links.map(Path::toString), options)
        }
        links.forEach(Files::deleteIfExists)
    }

    private fun holds(condition: Condition): Boolean = find(condition.key) == condition.expectedValue

    private fun find(key: Bytes): Bytes? {
        requireOwn(key)

        return database.rocks.get(data, key.shared)?.let(Bytes::owning)
    }

    private fun requireOwn(key: Bytes) {
        if (key !in range) throw OutsideRangeException()
    }

    private fun <T> read(operation: () -> T): T = database.read(range) {
        check(!isHalfReplaced) { "the data is half replaced" }
        operation()
    }

    /**
     * Gives the keys after the [remaining] range on to the [added] ranges, each with the index of
     * its last applied entry. The batch that moves this range to [index] holds all of it.
     */
    private fun shrinkTo(
        index: Long,
        remaining: KeyRange,
        added: Map<KeyRange, Long> = emptyMap(),
        addRaftState: (WriteBatch, KeyRange) -> Unit = { _, _ -> },
    ) {
        advanceTo(index, afterWrite = {
            if (added.isNotEmpty()) onRangesAdded(added.keys.toList())
            range = remaining
        }) { batch ->
            RangeList.put(batch, database, remaining)

            for ((range, appliedIndex) in added) {
                RangeList.put(batch, database, range)
                batch.putAppliedIndex(range, appliedIndex)
                addRaftState(batch, range)
            }
        }
    }

    private fun advanceTo(index: Long, afterWrite: () -> Unit = {}, addChanges: (WriteBatch) -> Unit) {
        check(index > appliedIndex) { "entry $index is already applied, the last applied entry is $appliedIndex" }

        WriteBatch().use { batch ->
            addChanges(batch)
            batch.putAppliedIndex(range, index)
            database.write(batch)
        }

        afterWrite()
        appliedIndex = index
    }

    private fun WriteBatch.putAppliedIndex(range: KeyRange, index: Long) =
        put(database.metadata, appliedIndexKeyOf(range), ByteBuffer.allocate(Long.SIZE_BYTES).putLong(index).array())

    private fun WriteBatch.add(mutation: Mutation) = when (mutation) {
        is Mutation.Put -> put(data, mutation.key.shared, mutation.value.shared)
        is Mutation.Delete -> delete(data, mutation.key.shared)
    }

    companion object {
        /** Returns 0 if no entry of [range] is applied yet. */
        fun readAppliedIndex(database: NodeDatabase, range: KeyRange, options: ReadOptions): Long =
            database.rocks.get(database.metadata, options, appliedIndexKeyOf(range))?.let { ByteBuffer.wrap(it).getLong() } ?: 0

        private fun appliedIndexKeyOf(range: KeyRange) = range.storageKey("applied_index".encodeToByteArray())
    }
}
