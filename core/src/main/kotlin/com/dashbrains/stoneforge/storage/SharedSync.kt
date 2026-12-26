package com.dashbrains.stoneforge.storage

import java.io.IOException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Lets all ranges of a node share the syncs of their write-ahead log. One [sync] runs at a time and
 * covers every write that was made before it started.
 *
 * It runs without the lock, so that callers of an earlier sync can leave meanwhile.
 */
internal class SharedSync(private val sync: () -> Unit) {

    private val lock = ReentrantLock()
    private val syncEnded = lock.newCondition()
    private var isRunning = false

    /** Syncs are numbered from 1 in the order they start. */
    private var lastStarted = 0L
    private var lastDurable = 0L
    private var failure: Throwable? = null

    /**
     * Returns once every earlier write of the caller is durable. After one sync has failed, all
     * later calls fail as well, because RocksDB may have lost what it could not sync.
     */
    fun awaitDurable() {
        lock.withLock {
            // A sync that already runs may have started before the caller's write.
            val needed = lastStarted + 1
            while (isRunning && lastDurable < needed) syncEnded.awaitUninterruptibly()

            if (lastDurable >= needed) return
            failure?.let { throw syncFailure(it) }

            lastStarted++
            isRunning = true
        }

        val cause = runCatching(sync).exceptionOrNull()

        lock.withLock {
            isRunning = false
            if (cause == null) lastDurable = lastStarted else failure = cause
            syncEnded.signalAll()
        }
        if (cause != null) throw syncFailure(cause)
    }

    private fun syncFailure(cause: Throwable) = IOException("the write-ahead log could not be synced", cause)
}
