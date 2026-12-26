package com.dashbrains.stoneforge.experiment

import io.microraft.executor.RaftNodeExecutor
import java.util.concurrent.Executor
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** The queue lock publishes tasks between workers. Only one worker owns a queue at a time. */
internal class RangeExecutor(
    private val workers: Executor,
    private val timer: ScheduledExecutorService,
) : RaftNodeExecutor {
    private val queue = ArrayDeque<Runnable>()
    private var running = false

    override fun execute(task: Runnable) {
        val launch = synchronized(queue) {
            queue.addLast(task)
            val idle = !running
            running = true
            idle
        }
        if (launch) workers.execute(::drain)
    }

    private fun drain() {
        // Bound one turn so a hot group cannot occupy a worker indefinitely.
        repeat(64) {
            val task = synchronized(queue) {
                queue.removeFirstOrNull() ?: run {
                    running = false
                    return
                }
            }

            try {
                task.run()
            } catch (failure: Throwable) {
                failure.printStackTrace()
                Runtime.getRuntime().halt(2)
            }
        }
        workers.execute(::drain)
    }

    override fun submit(task: Runnable) = execute(task)

    override fun schedule(task: Runnable, delay: Long, timeUnit: TimeUnit) {
        timer.schedule({ execute(task) }, delay, timeUnit)
    }
}
