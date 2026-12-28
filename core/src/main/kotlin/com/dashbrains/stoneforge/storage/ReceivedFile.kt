package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.Bytes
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
        /**
         * All ranges share one directory, so the name says whose transfer it belongs to. A transfer for
         * [range] has one file for each range that it brings, the [number]th of which this is.
         */
        fun nameOf(range: KeyRange, transferId: Long, number: Int) = "${prefixOf(range)}${java.lang.Long.toHexString(transferId)}-$number.sst"

        /** Deletes what earlier transfers for [range] left in [directory], except the files named in [keep]. */
        fun deleteOthers(directory: Path, range: KeyRange, keep: Collection<String>) = directory.listDirectoryEntries()
            .filter { it.name.startsWith(prefixOf(range)) && it.name !in keep }
            .forEach(Files::delete)

        /** Deletes what is left of ranges that are not among the [held] ones. A crash can come right after this node has given one up. */
        fun deleteForeign(directory: Path, held: Collection<KeyRange>) {
            val labels = held.mapTo(mutableSetOf(), KeyRange::label)

            directory.listDirectoryEntries().filter { it.name.substringBefore('-') !in labels }.forEach(Files::delete)
        }

        private fun prefixOf(range: KeyRange) = "${range.label}-"
    }
}

/**
 * A range that came with the data of the range it was cut from. A `null` [fileName] means that it holds
 * no entry.
 */
internal data class ReceivedRange(
    val id: Long,
    val start: Bytes,
    val appliedIndex: Long,
    val fileName: String?,
    /** Who kept the range when the split created it, or `null` for the nodes that created the cluster. */
    val firstMembers: GroupMembers?,
)
