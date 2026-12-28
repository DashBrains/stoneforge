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
 * Upkeep of the whole node has a thread of its own, and so do the calls for ranges on other nodes.
 *
 * MicroRaft's own executor keeps running delayed tasks after its shutdown, when the database may be
 * closed. This one does not.
 */
internal class RangeExecutors(private val nodeId: String) {

    /** Not a daemon, so that an application keeps running while its node does. Virtual threads always are daemons. */
    private val timer = ScheduledThreadPoolExecutor(1) { task -> Thread(task, "stoneforge-$nodeId-timer").apply { isDaemon = false } }
        .apply { executeExistingDelayedTasksAfterShutdownPolicy = false }

    private val executors = CopyOnWriteArrayList<RangeExecutor>()

    /** A platform thread, because upkeep can read much data. A virtual thread does not make room for the ranges meanwhile. */
    private val upkeep by lazy { RangeExecutor("stoneforge-$nodeId-upkeep", Thread.ofPlatform().daemon()).also(executors::add) }

    /** Apart from the upkeep, which can take long, because calls wait for it. */
    private val routing by lazy { RangeExecutor("stoneforge-$nodeId-routing").also(executors::add) }

    /** Whether the caller is a task of this node, or a callback that one of its tasks completed. */
    val isCurrentThread: Boolean get() = executors.any { it.isCurrentThread }

    /** Returns a new executor. Call this once for each replica. */
    fun forRange(range: KeyRange): RaftNodeExecutor = RangeExecutor("stoneforge-$nodeId-range-${range.label}").also(executors::add)

    /** Ends an executor from [forRange] after the tasks that it already has. None of them may use the database anymore. */
    fun release(executor: RaftNodeExecutor) {
        val released = executor as RangeExecutor
        executors -= released
        released.thread.shutdown()
    }

    /** Returns the one executor for work that belongs to no single range. */
    fun forUpkeep(): RaftNodeExecutor = upkeep

    /** Returns the one executor for the calls to ranges on other nodes and for the reports about ranges. */
    fun forRouting(): RaftNodeExecutor = routing

    /** Runs the tasks already queued and returns whether they finished in time. */
    fun shutdown(timeoutSeconds: Long): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds)
        timer.shutdown()
        executors.forEach { it.thread.shutdown() }

        return (executors.map { it.thread } + timer).all { it.awaitTermination(deadline - System.nanoTime(), TimeUnit.NANOSECONDS) }
    }

    private inner class RangeExecutor(name: String, threads: Thread.Builder = Thread.ofVirtual()) : RaftNodeExecutor {

        /** The thread that runs the tasks now. The pool replaces it only if it dies. */
        @Volatile
        private var worker: Thread? = null

        val thread = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
            threads.name(name).unstarted(task).also { worker = it }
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
