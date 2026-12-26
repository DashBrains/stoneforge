package com.dashbrains.stoneforge.storage

import org.rocksdb.ColumnFamilyDescriptor
import org.rocksdb.ColumnFamilyHandle
import org.rocksdb.ColumnFamilyOptions
import org.rocksdb.DBOptions
import org.rocksdb.RocksDB
import org.rocksdb.Snapshot
import org.rocksdb.Statistics
import org.rocksdb.WALRecoveryMode
import org.rocksdb.WriteBatch
import org.rocksdb.WriteOptions
import java.nio.file.Files
import java.nio.file.Path

/**
 * One node's RocksDB database. RocksDB locks the directory, so a second open fails, whether it
 * comes from this process or another one.
 *
 * User data, the Raft log and node metadata share one write-ahead log. RocksDB buffers that log
 * in memory until [sync], and recovery keeps a prefix of it, so a crash can lose the newest
 * unsynced writes but never reorder them.
 */
class NodeDatabase private constructor(
    internal val rocks: RocksDB,
    internal val userData: ColumnFamilyHandle,
    internal val raftLog: ColumnFamilyHandle,
    internal val metadata: ColumnFamilyHandle,
    /** Holds data files that arrive from other nodes until they are installed. RocksDB ignores it. */
    internal val receivedDirectory: Path,
    private val databaseOptions: DBOptions,
    private val familyOptions: ColumnFamilyOptions,
) : AutoCloseable {

    private val writeOptions = WriteOptions()
    private val openSnapshots = mutableSetOf<Snapshot>()

    /** Writes [batch] atomically. It becomes durable at the next [sync]. */
    internal fun write(batch: WriteBatch) = rocks.write(writeOptions, batch)

    /** Makes every earlier write durable. */
    internal fun sync() = rocks.flushWal(true)

    /** Pins the current contents for reading. RocksDB keeps all replaced data until [releaseSnapshot]. */
    internal fun openSnapshot(): Snapshot = rocks.snapshot.also(openSnapshots::add)

    internal fun releaseSnapshot(snapshot: Snapshot) {
        if (openSnapshots.remove(snapshot)) rocks.releaseSnapshot(snapshot)
    }

    override fun close() {
        openSnapshots.toList().forEach(::releaseSnapshot)
        listOf(userData, raftLog, metadata).forEach(ColumnFamilyHandle::close)
        writeOptions.close()
        try {
            rocks.closeE()
        } finally {
            databaseOptions.close()
            familyOptions.close()
        }
    }

    companion object {
        init {
            RocksDB.loadLibrary()
        }

        fun open(directory: Path): NodeDatabase = open(directory, statistics = null)

        /** Opens the database and counts its activity in [statistics]. */
        internal fun open(directory: Path, statistics: Statistics?): NodeDatabase {
            val receivedDirectory = directory.resolve("received")
            Files.createDirectories(receivedDirectory)

            val databaseOptions = DBOptions()
                .setCreateIfMissing(true)
                .setCreateMissingColumnFamilies(true)
                .setManualWalFlush(true)
                .setWalRecoveryMode(WALRecoveryMode.PointInTimeRecovery)
            statistics?.let(databaseOptions::setStatistics)
            val familyOptions = ColumnFamilyOptions()
            val families = listOf(RocksDB.DEFAULT_COLUMN_FAMILY, "raft_log".encodeToByteArray(), "metadata".encodeToByteArray())
                .map { name -> ColumnFamilyDescriptor(name, familyOptions) }
            val handles = mutableListOf<ColumnFamilyHandle>()

            val rocks = try {
                RocksDB.open(databaseOptions, directory.toString(), families, handles)
            } catch (failure: Exception) {
                databaseOptions.close()
                familyOptions.close()
                throw failure
            }

            return NodeDatabase(
                rocks = rocks,
                userData = handles[0],
                raftLog = handles[1],
                metadata = handles[2],
                receivedDirectory = receivedDirectory,
                databaseOptions = databaseOptions,
                familyOptions = familyOptions,
            )
        }
    }
}
