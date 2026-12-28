package com.dashbrains.stoneforge.simulation

import org.rocksdb.Statistics
import org.rocksdb.TickerType

/**
 * Makes a node wait [syncMillis] of virtual time for each sync of its database, which has to count them in
 * [statistics]. The node does nothing else meanwhile, while a real one goes on with its other ranges.
 *
 * The real sync happens before that time passes. After a crash in between, the disk would hold more than it
 * should, so [SimulatedCluster] refuses to crash such a node.
 */
internal class SimulatedDisk(private val loop: EventLoop, private val syncMillis: Long, private val statistics: Statistics) : AutoCloseable {

    private val waiting = ArrayDeque<() -> Unit>()
    private var syncsBeforeTask = 0L
    private var isRunningTask = false
    private var isClosed = false

    /** How long the syncs of the running task have taken so far. Whatever it does next happens that much later. */
    val delayMillis: Long get() = if (isRunningTask && !isClosed) (syncCount() - syncsBeforeTask) * syncMillis else 0

    /** Runs the [task] once all earlier ones and their syncs have finished. */
    fun run(task: () -> Unit) {
        waiting += task
        if (waiting.size == 1) runNext()
    }

    private fun runNext() {
        if (isClosed) return

        syncsBeforeTask = syncCount()
        isRunningTask = true
        waiting.first().invoke()
        val busyMillis = delayMillis
        isRunningTask = false

        loop.after(busyMillis) {
            waiting.removeFirst()
            if (waiting.isNotEmpty()) runNext()
        }
    }

    private fun syncCount(): Long = statistics.getTickerCount(TickerType.WAL_FILE_SYNCED)

    /** The database that counts in the [statistics] can still be open. */
    override fun close() {
        isClosed = true
        statistics.close()
    }
}
