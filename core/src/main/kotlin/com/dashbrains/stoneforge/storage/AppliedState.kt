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
import org.rocksdb.WriteBatch
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.name

/** An answer with values ends with the one that brings it to this size. */
internal const val MAX_ANSWER_BYTES = 1024 * 1024

/**
 * The user data of one range, produced by applying the replicated log of that range in order. It
 * never touches a key outside the range.
 *
 * The index of the last applied entry is written in the same batch as its changes. After a
 * crash the data and the index therefore agree, and replay can skip what is already there.
 *
 * One thread applies entries and replaces the data. Any thread may call [get], [getMany] and [scan].
 */
internal class AppliedState(private val database: NodeDatabase, val range: KeyRange) {

    private val appliedIndexKey = range.storageKey("applied_index".encodeToByteArray())

    /** Set by the first step of a replacement and cleared by the last. It changes only while no read runs. */
    private var isHalfReplaced = false

    /** Moves forward only after the data of the entry can be read. */
    @Volatile
    var appliedIndex: Long = readAppliedIndex()
        private set

    /** Applies the entry at [index]. The caller must skip entries up to [appliedIndex]. */
    fun apply(index: Long, write: Write): WriteResult {
        write.mutations.forEach { requireOwn(it.key) }
        val failed = write.conditions.firstOrNull { !holds(it) }

        advanceTo(index) { batch ->
            if (failed == null) write.mutations.forEach { batch.add(it) }
        }

        return if (failed == null) WriteResult.Applied else WriteResult.ConditionFailed(failed.key)
    }

    /** Records that the entry at [index] is applied when it changes no user data. */
    fun applyEmpty(index: Long) = advanceTo(index) {}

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
        val nextRange = range.end?.takeIf { scan.end == null || it < scan.end }
        val end = nextRange ?: scan.end
        val entries = mutableListOf<Entry>()
        var size = 0L

        database.rocks.newIterator(database.userData).use { iterator ->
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

    /** Pins the current data of the range so that it can be sent to another node while new writes are applied. */
    fun openView(): StateView = StateView(database, range, appliedIndex)

    /**
     * Replaces all data of the range with [file], or with nothing if that is `null`, and moves to
     * [index]. Reads of other ranges continue meanwhile.
     *
     * A crash part way leaves a mixture behind, with the old index. The caller must have stored
     * durably that this has to run, and must run it again before it uses the data. If this fails,
     * all reads of the range fail until it has succeeded.
     */
    fun replaceWith(file: Path?, index: Long) = database.exclusively(range) {
        replaceEntries(file)

        advanceTo(index) {}
        database.sync()
        isHalfReplaced = false
    }

    /** The part of [replaceWith] that a crash can interrupt or leave without its new index. */
    fun replaceEntries(file: Path?) = database.exclusively(range) {
        isHalfReplaced = true

        deleteAll()
        file?.let(::ingest)
    }

    private fun deleteAll() {
        val start = range.start.toByteArray()

        WriteBatch().use { batch ->
            if (range.end != null) {
                batch.deleteRange(database.userData, start, range.end.toByteArray())
            } else {
                val lastKey = lastKey() ?: return
                batch.deleteRange(database.userData, start, lastKey)
                batch.delete(database.userData, lastKey)
            }

            database.write(batch)
        }
    }

    /** The last key of the store, or `null` if it lies before this range. */
    private fun lastKey(): ByteArray? = database.rocks.newIterator(database.userData).use { iterator ->
        iterator.seekToLast()
        iterator.status()

        if (iterator.isValid) iterator.key().takeIf { Bytes.of(it) in range } else null
    }

    /** Hands RocksDB a second link to [file], because it takes the file away and a crash may need it again. */
    private fun ingest(file: Path) {
        val link = file.resolveSibling("${file.name}.ingest")
        Files.deleteIfExists(link)
        Files.createLink(link, file)

        IngestExternalFileOptions().setMoveFiles(true).use { options ->
            database.rocks.ingestExternalFile(database.userData, listOf(link.toString()), options)
        }
        Files.deleteIfExists(link)
    }

    private fun holds(condition: Condition): Boolean = find(condition.key) == condition.expectedValue

    private fun find(key: Bytes): Bytes? {
        requireOwn(key)

        return database.rocks.get(database.userData, key.toByteArray())?.let(Bytes::of)
    }

    private fun requireOwn(key: Bytes) = check(key in range) { "a key lies outside range ${range.id}" }

    private fun <T> read(operation: () -> T): T = database.read(range) {
        check(!isHalfReplaced) { "the data is half replaced" }
        operation()
    }

    private fun advanceTo(index: Long, addChanges: (WriteBatch) -> Unit) {
        check(index > appliedIndex) { "entry $index is already applied, the last applied entry is $appliedIndex" }

        WriteBatch().use { batch ->
            addChanges(batch)
            batch.put(database.metadata, appliedIndexKey, ByteBuffer.allocate(Long.SIZE_BYTES).putLong(index).array())
            database.write(batch)
        }

        appliedIndex = index
    }

    private fun WriteBatch.add(mutation: Mutation) = when (mutation) {
        is Mutation.Put -> put(database.userData, mutation.key.toByteArray(), mutation.value.toByteArray())
        is Mutation.Delete -> delete(database.userData, mutation.key.toByteArray())
    }

    private fun readAppliedIndex(): Long =
        database.rocks.get(database.metadata, appliedIndexKey)?.let { ByteBuffer.wrap(it).getLong() } ?: 0
}
