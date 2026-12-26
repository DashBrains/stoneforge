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

private const val MAX_ANSWER_BYTES = 1024 * 1024
private val APPLIED_INDEX_KEY = "applied_index".encodeToByteArray()

/**
 * The user data produced by applying the replicated log in order.
 *
 * The index of the last applied entry is written in the same batch as its changes. After a
 * crash the data and the index therefore agree, and replay can skip what is already there.
 */
internal class AppliedState(private val database: NodeDatabase) {

    @Volatile
    var appliedIndex: Long = readAppliedIndex()
        private set

    /** Applies the entry at [index]. The caller must skip entries up to [appliedIndex]. */
    fun apply(index: Long, write: Write): WriteResult {
        val failed = write.conditions.firstOrNull { !holds(it) }

        advanceTo(index) { batch ->
            if (failed == null) write.mutations.forEach { batch.add(it) }
        }

        return if (failed == null) WriteResult.Applied else WriteResult.ConditionFailed(failed.key)
    }

    /** Records that the entry at [index] is applied when it changes no user data. */
    fun applyEmpty(index: Long) = advanceTo(index) {}

    fun get(key: Bytes): Bytes? = database.rocks.get(database.userData, key.toByteArray())?.let(Bytes::of)

    /** Returns the values of the first [keys], and stops once they reach [maxBytes]. */
    fun getMany(keys: List<Bytes>, maxBytes: Int = MAX_ANSWER_BYTES): List<Bytes?> {
        val values = mutableListOf<Bytes?>()
        var size = 0L

        for (key in keys) {
            if (size >= maxBytes) break

            val value = get(key)
            values += value
            size += entrySize(Bytes.EMPTY, value)
        }

        return values
    }

    fun scan(scan: Scan, maxBytes: Int = MAX_ANSWER_BYTES): ScanPage {
        val entries = mutableListOf<Entry>()
        var size = 0L

        database.rocks.newIterator(database.userData).use { iterator ->
            iterator.seek(scan.start.toByteArray())

            while (iterator.isValid) {
                val key = Bytes.of(iterator.key())

                if (scan.end != null && key >= scan.end) return ScanPage(entries, nextKey = null)
                if (entries.size == scan.limit || size >= maxBytes) return ScanPage(entries, nextKey = key)

                val value = Bytes.of(iterator.value())
                entries += Entry(key, value)
                size += entrySize(key, value)
                iterator.next()
            }

            // An iterator also becomes invalid when a read fails.
            iterator.status()
        }

        return ScanPage(entries, nextKey = null)
    }

    /** Pins the current data so that it can be sent to another node while new writes are applied. */
    fun openView(): StateView = StateView(database, appliedIndex)

    /**
     * Replaces all data with [file], or with nothing if that is `null`, and moves to [index].
     *
     * A crash part way leaves a mixture behind, with the old index. The caller must have stored
     * durably that this has to run, and must run it again before it uses the data.
     */
    fun replaceWith(file: Path?, index: Long) {
        replaceEntries(file)

        advanceTo(index) {}
        database.sync()
    }

    /** The part of [replaceWith] that a crash can interrupt or leave without its new index. */
    fun replaceEntries(file: Path?) {
        deleteAll()
        file?.let(::ingest)
    }

    private fun deleteAll() {
        val lastKey = database.rocks.newIterator(database.userData).use { iterator ->
            iterator.seekToLast()
            if (iterator.isValid) iterator.key() else null.also { iterator.status() }
        } ?: return

        WriteBatch().use { batch ->
            batch.deleteRange(database.userData, ByteArray(0), lastKey)
            batch.delete(database.userData, lastKey)
            database.write(batch)
        }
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

    private fun holds(condition: Condition): Boolean = get(condition.key) == condition.expectedValue

    private fun advanceTo(index: Long, addChanges: (WriteBatch) -> Unit) {
        check(index > appliedIndex) { "entry $index is already applied, the last applied entry is $appliedIndex" }

        WriteBatch().use { batch ->
            addChanges(batch)
            batch.put(database.metadata, APPLIED_INDEX_KEY, ByteBuffer.allocate(Long.SIZE_BYTES).putLong(index).array())
            database.write(batch)
        }

        appliedIndex = index
    }

    private fun WriteBatch.add(mutation: Mutation) = when (mutation) {
        is Mutation.Put -> put(database.userData, mutation.key.toByteArray(), mutation.value.toByteArray())
        is Mutation.Delete -> delete(database.userData, mutation.key.toByteArray())
    }

    private fun readAppliedIndex(): Long =
        database.rocks.get(database.metadata, APPLIED_INDEX_KEY)?.let { ByteBuffer.wrap(it).getLong() } ?: 0
}
