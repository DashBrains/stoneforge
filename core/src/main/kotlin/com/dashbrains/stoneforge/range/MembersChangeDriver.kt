package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.raft.MembersStep
import io.microraft.executor.RaftNodeExecutor
import java.time.Clock
import java.util.concurrent.CompletableFuture
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

private const val RETRY_MILLIS = 250L
private const val CHECK_NODE_AGAIN_MILLIS = 1_000L

/** Runs the asynchronous steps of one membership change on the upkeep executor. */
internal class MembersChangeDriver(
    private val executor: RaftNodeExecutor,
    private val clock: Clock,
    private val hasEnded: () -> Boolean,
    private val fail: (Throwable) -> Unit,
    private val progress: (String) -> Unit = {},
) {
    fun whenReady(check: () -> CompletableFuture<String?>, ready: () -> Unit) {
        check().whenComplete { problem, failure ->
            dispatch {
                when {
                    failure != null -> fail(failure)
                    problem != null -> {
                        progress(problem)
                        waitUntil(clock.millis() + CHECK_NODE_AGAIN_MILLIS) { whenReady(check, ready) }
                    }
                    else -> ready()
                }
            }
        }
    }

    /** Asks for one step. [next] goes on after each one that does not end the change, and after a failure. */
    fun advance(
        part: String,
        operation: () -> CompletableFuture<MembersStep>,
        next: () -> Unit,
        onDone: (MembersStep.Done) -> Unit,
    ): Unit = await(part, operation, next) { step ->
        progress("$part: ${step.description()}")
        if (hasEnded()) return@await

        when (step) {
            is MembersStep.Done -> onDone(step)
            is MembersStep.Refused -> fail(IllegalArgumentException(step.reason))
            is MembersStep.Wait -> retry(next)
            else -> dispatch(next)
        }
    }

    private fun await(
        part: String,
        operation: () -> CompletableFuture<MembersStep>,
        repeat: () -> Unit,
        accept: (MembersStep) -> Unit,
    ) {
        if (hasEnded()) return

        operation().whenComplete { answer, failure ->
            dispatch {
                when (failure) {
                    null -> accept(answer)
                    is StoreException.Unavailable -> {
                        progress("$part: waiting for the range to be available")
                        retry(repeat)
                    }
                    is StoreException.OutcomeUnknown -> {
                        progress("$part: waiting to confirm the last step")
                        retry(repeat)
                    }
                    else -> fail(failure)
                }
            }
        }
    }

    fun retry(task: () -> Unit) = waitUntil(clock.millis() + RETRY_MILLIS, task)

    private fun waitUntil(retryAt: Long, task: () -> Unit) {
        if (hasEnded()) return

        val remaining = retryAt - clock.millis()
        if (remaining <= 0) return task()

        try {
            executor.schedule({ waitUntil(retryAt, task) }, remaining, TimeUnit.MILLISECONDS)
        } catch (stopped: RejectedExecutionException) {
            fail(StoreException.Unavailable(stopped))
        }
    }

    fun dispatch(task: () -> Unit) {
        try {
            executor.execute { if (!hasEnded()) task() }
        } catch (stopped: RejectedExecutionException) {
            fail(StoreException.Unavailable(stopped))
        }
    }
}

internal fun MembersStep.description(): String = when (this) {
    is MembersStep.AddLearner -> "added $nodeId as a learner"
    is MembersStep.Remove -> "removed $nodeId"
    is MembersStep.Promote -> "promoted $nodeId to voter"
    is MembersStep.Wait -> reason
    is MembersStep.Refused -> reason
    is MembersStep.Done -> "complete"
}
