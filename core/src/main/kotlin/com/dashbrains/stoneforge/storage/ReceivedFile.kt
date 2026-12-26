package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.Entry
import org.rocksdb.EnvOptions
import org.rocksdb.Options
import org.rocksdb.SstFileWriter
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/** Collects entries from another node, in key order, in a file that [AppliedState.replaceWith] can load. */
internal class ReceivedFile(private val path: Path) : AutoCloseable {

    private val envOptions = EnvOptions()
    private val options = Options()
    private val writer = SstFileWriter(envOptions, options)

    var isEmpty = true
        private set

    init {
        try {
            writer.open(path.toString())
        } catch (failure: Exception) {
            close()
            throw failure
        }
    }

    fun append(entries: List<Entry>) {
        entries.forEach { (key, value) -> writer.put(key.toByteArray(), value.toByteArray()) }
        if (entries.isNotEmpty()) isEmpty = false
    }

    /** Makes the file durable. RocksDB cannot write a file without entries, so an empty one is removed. */
    fun finish() {
        if (isEmpty) return discard()

        writer.finish()
        close()
        FileChannel.open(path.parent, StandardOpenOption.READ).use { it.force(true) }
    }

    fun discard() {
        close()
        Files.deleteIfExists(path)
    }

    override fun close() {
        writer.close()
        options.close()
        envOptions.close()
    }

    companion object {
        /** All ranges share one directory, so the name says whose file it is. */
        fun nameOf(range: KeyRange, transferId: Long) = "${prefixOf(range)}${java.lang.Long.toHexString(transferId)}.sst"

        /** Deletes what earlier transfers of [range] left in [directory], except the file named [keep]. */
        fun deleteOthers(directory: Path, range: KeyRange, keep: String?) = directory.listDirectoryEntries()
            .filter { it.name.startsWith(prefixOf(range)) && it.name != keep }
            .forEach(Files::delete)

        private fun prefixOf(range: KeyRange) = "${range.id}-"
    }
}
