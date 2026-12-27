package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.storage.KeyRange
import io.microraft.executor.RaftNodeExecutor
import org.slf4j.LoggerFactory
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

private val logger = LoggerFactory.getLogger(RangeExecutors::class.java)

/**
 * Gives each range of a node a virtual thread, which runs the tasks of the range in order. While a
 * range waits for the disk, the others continue. All ranges share one timer for delayed tasks.
 *
 * MicroRaft's own executor keeps running delayed tasks after its shutdown, when the database may be
 * closed. This one does not.
 */
internal class RangeExecutors(private val nodeId: String) {

    /** Not a daemon, so that an application keeps running while its node does. Virtual threads always are daemons. */
    private val timer = ScheduledThreadPoolExecutor(1) { task -> Thread(task, "stoneforge-$nodeId-timer").apply { isDaemon = false } }
        .apply { executeExistingDelayedTasksAfterShutdownPolicy = false }

    private val executors = CopyOnWriteArrayList<RangeExecutor>()
    private val upkeep by lazy { RangeExecutor("stoneforge-$nodeId-upkeep").also(executors::add) }

    /** Whether the caller is a range or upkeep task, or a callback that one of them completed. */
    val isCurrentThread: Boolean get() = executors.any { it.isCurrentThread }

    /** Returns a new executor. Call this once for each range. */
    fun forRange(range: KeyRange): RaftNodeExecutor = RangeExecutor("stoneforge-$nodeId-range-${range.label}").also(executors::add)

    /** Upkeep tasks share one virtual thread on the node. */
    fun forUpkeep(): RaftNodeExecutor = upkeep

    /** Runs the tasks already queued and returns whether they finished in time. */
    fun shutdown(timeoutSeconds: Long): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds)
        timer.shutdown()
        executors.forEach { it.thread.shutdown() }

        return (executors.map { it.thread } + timer).all { it.awaitTermination(deadline - System.nanoTime(), TimeUnit.NANOSECONDS) }
    }

    private inner class RangeExecutor(name: String) : RaftNodeExecutor {

        /** The thread that runs the tasks now. The pool replaces it only if it dies. */
        @Volatile
        private var worker: Thread? = null

        val thread = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
            Thread.ofVirtual().name(name).unstarted(task).also { worker = it }
        }

        val isCurrentThread: Boolean get() = Thread.currentThread() === worker

        override fun execute(task: Runnable) = thread.execute(logged(task))

        override fun submit(task: Runnable) = execute(task)

        override fun schedule(task: Runnable, delay: Long, timeUnit: TimeUnit) = droppedAfterShutdown {
            timer.schedule({ droppedAfterShutdown { execute(task) } }, delay, timeUnit)
        }

        /** The task that schedules another one after the shutdown is among the last to run, so nothing waits for it. */
        private fun droppedAfterShutdown(start: () -> Unit) {
            try {
                start()
            } catch (stopped: RejectedExecutionException) {
                logger.debug("dropped a delayed task after the shutdown", stopped)
            }
        }

        /** A failure must not end the thread, and nobody else would report it. */
        private fun logged(task: Runnable) = Runnable {
            try {
                task.run()
            } catch (failure: Throwable) {
                logger.error("a replica task failed", failure)
            }
        }
    }
}
