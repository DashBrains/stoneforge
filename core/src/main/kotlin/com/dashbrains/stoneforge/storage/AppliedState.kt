package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Condition
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Mutation
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.ScanPage
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import org.rocksdb.WriteBatch
import java.nio.ByteBuffer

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

    fun scan(scan: Scan): ScanPage {
        val entries = mutableListOf<Entry>()

        database.rocks.newIterator(database.userData).use { iterator ->
            iterator.seek(scan.start.toByteArray())

            while (iterator.isValid) {
                val key = Bytes.of(iterator.key())

                if (scan.end != null && key >= scan.end) return ScanPage(entries, nextKey = null)
                if (entries.size == scan.limit) return ScanPage(entries, nextKey = key)

                entries += Entry(key, Bytes.of(iterator.value()))
                iterator.next()
            }

            // An iterator also becomes invalid when a read fails.
            iterator.status()
        }

        return ScanPage(entries, nextKey = null)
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
