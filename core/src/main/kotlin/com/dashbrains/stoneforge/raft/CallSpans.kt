package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.storage.CallMovedException
import com.dashbrains.stoneforge.storage.KeyRange
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.StatusCode
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException

/** Records the calls that one replica answers. */
internal class CallSpans(openTelemetry: OpenTelemetry, private val nodeId: String, private val range: KeyRange) {

    private val tracer = openTelemetry.getTracer("com.dashbrains.stoneforge")

    /**
     * Runs [call] in a span. It completes a new future rather than returning a dependent stage,
     * because a dependent stage would hand callers a [CompletionException] around the failure.
     */
    fun <T> traced(name: String, consistency: Consistency? = null, call: () -> CompletableFuture<T>): CompletableFuture<T> =
        traced(name, consistency, finish = { it }, call)

    fun <T, R> traced(name: String, consistency: Consistency? = null, finish: (T) -> R, call: () -> CompletableFuture<T>): CompletableFuture<R> {
        val span = tracer.spanBuilder("stoneforge.$name")
            .setAttribute("stoneforge.node", nodeId)
            .setAttribute("stoneforge.range", range.label)
            .startSpan()
        consistency?.let { span.setAttribute("stoneforge.consistency", it.name.lowercase()) }
        val result = CompletableFuture<R>()

        call().whenComplete { value, failure ->
            span.finish(failure)

            if (failure == null) result.complete(finish(value)) else result.completeExceptionally(failure)
        }

        return result
    }

    private fun Span.finish(failure: Throwable?) {
        // A call that moves on has a span there as well.
        if (failure != null && failure !is CallMovedException) {
            recordException(failure)
            setStatus(StatusCode.ERROR)
        }

        end()
    }
}
