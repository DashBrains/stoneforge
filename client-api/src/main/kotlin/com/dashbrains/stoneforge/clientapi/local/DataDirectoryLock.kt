package com.dashbrains.stoneforge.clientapi.local

import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/**
 * Exclusive lock on a node's data directory, per ADR 0001/0011: opening the same data
 * directory from two engine instances is rejected. Backed by a real OS-level advisory
 * file lock on a `LOCK` file inside the directory, so this is enforced across process
 * boundaries, not only within one JVM. Owned by the local-embedded packaging adapter
 * itself (mirrors standalone-node's own copy) rather than shared through storage-engine,
 * since client-api's module boundary does not reach storage-engine directly and
 * packaging adapters each own their own lifecycle/resource integration per ADR 0001.
 */
class DataDirectoryLock private constructor(
    private val channel: FileChannel,
    private val lock: FileLock,
) : AutoCloseable {

    override fun close() {
        // channel.close() must run even if lock.release() throws, or the file
        // descriptor leaks and the directory stays locked for the rest of the
        // process's life despite the caller believing shutdown completed.
        try {
            lock.release()
        } finally {
            channel.close()
        }
    }

    companion object {
        fun acquire(dataDir: Path): DataDirectoryLock {
            Files.createDirectories(dataDir)
            val lockPath = dataDir.resolve("LOCK")
            val channel = FileChannel.open(
                lockPath,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
            )
            val lock = try {
                channel.tryLock()
            } catch (e: OverlappingFileLockException) {
                null
            }
            if (lock == null) {
                channel.close()
                throw IllegalStateException(
                    "data directory is already locked by another process: $dataDir",
                )
            }
            return DataDirectoryLock(channel, lock)
        }
    }
}
