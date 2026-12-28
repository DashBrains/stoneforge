package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.ScanPage
import com.dashbrains.stoneforge.entrySize
import org.rocksdb.ColumnFamilyHandle
import org.rocksdb.IngestExternalFileOptions
import org.rocksdb.WriteBatch
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.name

/** The entries of one column [family], which several ranges can share. The caller decides which keys are its own. */
internal class StoredKeys(private val database: NodeDatabase, private val family: ColumnFamilyHandle) {

    fun get(key: Bytes): Bytes? = database.rocks.get(family, key.shared)?.let(Bytes::owning)

    /** Reads from the start of [scan] up to the end of [range]. The iterator shows the data as it was when it opened, so the page is one consistent view. */
    fun readPage(range: KeyRange, scan: Scan, maxBytes: Int): ScanPage {
        val nextRange = range.end?.takeIf { KeyRange.isBefore(it, scan.end) }
        val end = nextRange ?: scan.end
        val entries = mutableListOf<Entry>()
        var size = 0L

        database.rocks.newIterator(family).use { iterator ->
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

    /** Adds the deletion of the keys from [start] up to [end] to [batch]. A `null` [end] means up to the last key. */
    fun delete(batch: WriteBatch, start: Bytes, end: Bytes?) {
        if (end != null) return batch.deleteRange(family, start.toByteArray(), end.toByteArray())

        // RocksDB has no name for the end of all keys, and the end that it takes is not deleted.
        val lastKey = lastKey()?.takeIf { it >= start }?.toByteArray() ?: return
        batch.deleteRange(family, start.toByteArray(), lastKey)
        batch.delete(family, lastKey)
    }

    private fun lastKey(): Bytes? = database.rocks.newIterator(family).use { iterator ->
        iterator.seekToLast()
        iterator.status()

        if (iterator.isValid) Bytes.of(iterator.key()) else null
    }

    /** Hands RocksDB a second link to each file, because it takes the files away and a crash may need them again. */
    fun ingest(files: List<Path>) {
        val links = files.map { it.resolveSibling("${it.name}.ingest") }
        links.forEach(Files::deleteIfExists)
        links.zip(files).forEach { (link, file) -> Files.createLink(link, file) }

        IngestExternalFileOptions().setMoveFiles(true).use { options ->
            database.rocks.ingestExternalFile(family, links.map(Path::toString), options)
        }
        links.forEach(Files::deleteIfExists)
    }
}
