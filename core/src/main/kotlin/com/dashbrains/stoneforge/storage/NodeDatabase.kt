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
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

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

    /** Many reads run at once. A replacement of all data and [close] each run alone. */
    private val access = ReentrantReadWriteLock()
    private var isClosed = false

    /**
     * Runs [operation], which any thread may do at any time. It fails once the database is closed,
     * because touching a closed database crashes the JVM.
     */
    internal fun <T> read(operation: () -> T): T = access.read {
        check(!isClosed) { "the database is closed" }
        operation()
    }

    /** Runs [change] while no [read] runs. Other work on the database is not held back, so the caller must not overlap it. */
    internal fun <T> exclusively(change: () -> T): T = access.write {
        check(!isClosed) { "the database is closed" }
        change()
    }

    /** Writes [batch] atomically. It becomes durable at the next [sync]. */
    internal fun write(batch: WriteBatch) = rocks.write(writeOptions, batch)

    /** Makes every earlier write durable. */
    internal fun sync() = rocks.flushWal(true)

    /** Pins the current contents for reading. RocksDB keeps all replaced data until [releaseSnapshot]. */
    internal fun openSnapshot(): Snapshot = rocks.snapshot.also(openSnapshots::add)

    internal fun releaseSnapshot(snapshot: Snapshot) {
        if (openSnapshots.remove(snapshot)) rocks.releaseSnapshot(snapshot)
    }

    /** Waits for each running [read]. The caller must have ended all other work on the database. */
    override fun close(): Unit = access.write {
        if (isClosed) return

        isClosed = true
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
