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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * One node's RocksDB database. RocksDB locks the directory, so a second open fails, whether it
 * comes from this process or another one.
 *
 * All ranges share the database. User data, the records of the nodes, the Raft logs and the metadata have one write-ahead log.
 * RocksDB buffers that log in memory until [sync], and recovery keeps a prefix of it, so a crash can
 * lose the newest unsynced writes but never reorder them.
 */
class NodeDatabase private constructor(
    internal val rocks: RocksDB,
    internal val userData: ColumnFamilyHandle,
    internal val raftLog: ColumnFamilyHandle,
    internal val metadata: ColumnFamilyHandle,
    private val clusterData: ColumnFamilyHandle,
    /** Holds data files that arrive from other nodes until they are installed. RocksDB ignores it. */
    internal val receivedDirectory: Path,
    private val databaseOptions: DBOptions,
    private val familyOptions: ColumnFamilyOptions,
) : AutoCloseable {

    private val writeOptions = WriteOptions()
    private val openSnapshots: MutableSet<Snapshot> = ConcurrentHashMap.newKeySet()
    private val sharedSync = SharedSync { rocks.flushWal(true) }

    /** Everything that uses the database holds this together, and only [close] holds it alone. */
    private val access = ReentrantReadWriteLock()

    /** By the ID of the range. Reads of a range hold its lock together, and a replacement of its data holds it alone. */
    private val rangeAccess = ConcurrentHashMap<Long, ReentrantReadWriteLock>()
    private var isClosed = false

    /**
     * Runs [operation] on the data of [range], which any thread may do at any time. It fails once the
     * database is closed, because touching a closed database crashes the JVM.
     */
    internal fun <T> read(range: KeyRange, operation: () -> T): T = whileOpen { accessTo(range).read(operation) }

    /**
     * Runs [change] while no [read] of the same [range] runs. Reads of other ranges continue. Other
     * work on this range is not held back, so the caller must not overlap it.
     */
    internal fun <T> exclusively(range: KeyRange, change: () -> T): T = whileOpen { accessTo(range).write(change) }

    /** Where the applied data of [range] lies. */
    internal fun dataOf(range: KeyRange): ColumnFamilyHandle = if (range.isCluster) clusterData else userData

    /** Writes [batch] atomically. It becomes durable at the next [sync]. */
    internal fun write(batch: WriteBatch) = rocks.write(writeOptions, batch)

    /** Makes every earlier write durable. Several threads can share the work of one sync. */
    internal fun sync() = sharedSync.awaitDurable()

    /** Pins the current contents for reading. RocksDB keeps all replaced data until [releaseSnapshot]. */
    internal fun openSnapshot(): Snapshot = rocks.snapshot.also(openSnapshots::add)

    internal fun releaseSnapshot(snapshot: Snapshot) {
        if (openSnapshots.remove(snapshot)) rocks.releaseSnapshot(snapshot)
    }

    private fun accessTo(range: KeyRange) = rangeAccess.computeIfAbsent(range.id) { ReentrantReadWriteLock() }

    private fun <T> whileOpen(operation: () -> T): T = access.read {
        check(!isClosed) { "the database is closed" }
        operation()
    }

    /** Waits for each running [read] and [exclusively]. The caller must have ended all other work on the database. */
    override fun close(): Unit = access.write {
        if (isClosed) return

        isClosed = true
        openSnapshots.toList().forEach(::releaseSnapshot)
        listOf(userData, raftLog, metadata, clusterData).forEach(ColumnFamilyHandle::close)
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
            val names = listOf("raft_log", "metadata", "cluster").map(String::encodeToByteArray)
            val families = (listOf(RocksDB.DEFAULT_COLUMN_FAMILY) + names).map { name -> ColumnFamilyDescriptor(name, familyOptions) }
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
                clusterData = handles[3],
                receivedDirectory = receivedDirectory,
                databaseOptions = databaseOptions,
                familyOptions = familyOptions,
            )
        }
    }
}
