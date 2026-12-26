package com.dashbrains.stoneforge.raft

import io.microraft.executor.RaftNodeExecutor
import org.slf4j.LoggerFactory
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

private val logger = LoggerFactory.getLogger(ReplicaExecutor::class.java)

/**
 * Runs all tasks of one replica on one thread. MicroRaft's own executor also does that, but it
 * keeps running delayed tasks after its shutdown, when the database may be closed.
 */
internal class ReplicaExecutor(nodeId: String) : RaftNodeExecutor {

    /** The thread that runs the tasks now. The pool replaces it only if it dies. */
    @Volatile
    private var worker: Thread? = null

    private val thread = ScheduledThreadPoolExecutor(1) { task -> Thread(task, "stoneforge-$nodeId").also { worker = it } }
        .apply { executeExistingDelayedTasksAfterShutdownPolicy = false }

    /** Whether the caller is one of the tasks, or a callback that one of them completed. */
    val isCurrentThread: Boolean get() = Thread.currentThread() === worker

    override fun execute(task: Runnable) = thread.execute(logged(task))

    override fun submit(task: Runnable) = execute(task)

    override fun schedule(task: Runnable, delay: Long, timeUnit: TimeUnit) {
        try {
            thread.schedule(logged(task), delay, timeUnit)
        } catch (stopped: RejectedExecutionException) {
            // The task that schedules this one is the last to run, so nothing waits for it.
            logger.debug("dropped a delayed task after the shutdown", stopped)
        }
    }

    /** Runs the tasks already queued and returns whether they finished in time. */
    fun shutdown(timeoutSeconds: Long): Boolean {
        thread.shutdown()

        return thread.awaitTermination(timeoutSeconds, TimeUnit.SECONDS)
    }

    /** The thread pool would keep the failure in a future that nobody reads. */
    private fun logged(task: Runnable) = Runnable {
        try {
            task.run()
        } catch (failure: Throwable) {
            logger.error("a replica task failed", failure)
        }
    }
}
