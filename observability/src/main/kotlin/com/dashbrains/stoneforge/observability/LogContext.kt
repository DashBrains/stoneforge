package com.dashbrains.stoneforge.observability

import io.opentelemetry.api.trace.Span
import org.slf4j.MDC

/**
 * Correlation-context keys carried by every structured log line where applicable, and
 * the scoped helper that sets/restores them. Field names match the identifiers already
 * used throughout the architecture and API documents (request/operation identity,
 * range/replica identity, Raft position) so log correlation lines up with the
 * request/response headers and audit records those documents already require.
 *
 * Only pass identifiers through [withContext] — never a key, value, credential, or
 * certificate. Wrap anything that must never reach a log line in [Redacted] instead.
 */
object LogContext {
    const val REQUEST_ID = "requestId"
    const val OPERATION_ID = "operationId"
    const val NODE_ID = "nodeId"
    const val CLUSTER_ID = "clusterId"
    const val RESTORE_EPOCH = "restoreEpoch"
    const val RANGE_ID = "rangeId"
    const val DESCRIPTOR_GENERATION = "descriptorGeneration"
    const val ROUTING_EPOCH = "routingEpoch"
    const val REPLICA_ID = "replicaId"
    const val RAFT_TERM = "raftTerm"
    const val APPLIED_INDEX = "appliedIndex"
    const val TRACE_ID = "traceId"
    const val SPAN_ID = "spanId"

    /**
     * Runs [block] with the given correlation fields present in the logging MDC,
     * restoring whatever was there before (per key) afterward, including on exception.
     */
    inline fun <T> withContext(vararg fields: Pair<String, String>, block: () -> T): T {
        val previous = fields.map { (key, _) -> key to MDC.get(key) }
        fields.forEach { (key, value) -> MDC.put(key, value) }
        try {
            return block()
        } finally {
            previous.forEach { (key, value) ->
                if (value == null) MDC.remove(key) else MDC.put(key, value)
            }
        }
    }

    /**
     * The [TRACE_ID]/[SPAN_ID] fields for whichever span is current (per
     * [io.opentelemetry.api.trace.Span.current]), or empty when no span is active —
     * e.g. outside any [Tracing.withSpan] call, or before an application edge installs
     * a real [Tracing.openTelemetry] SDK. Pass the result straight into [withContext]
     * to correlate a log line with the active trace: `LogContext.withContext(*LogContext.currentTraceFields().toTypedArray()) { ... }`.
     */
    fun currentTraceFields(): List<Pair<String, String>> {
        val spanContext = Span.current().spanContext
        return if (spanContext.isValid) {
            listOf(TRACE_ID to spanContext.traceId, SPAN_ID to spanContext.spanId)
        } else {
            emptyList()
        }
    }
}

/**
 * Wraps a value that must never appear in a log line, error message, or trace
 * attribute — request values, keys, credentials, tokens, and certificate material.
 * [toString] always returns a fixed placeholder regardless of the wrapped value, so an
 * accidental `logger.info("$secret")` cannot leak it, and the wrapped value is
 * `private` so it cannot leak via an implicit `.value` property access either —
 * [reveal] is the sole, deliberately-named, grep-able escape hatch for legitimate use
 * (e.g. handing a credential to an actual auth call). Never call [reveal] to log,
 * format, or otherwise render the value; that defeats the point of this wrapper.
 */
@JvmInline
value class Redacted<T>(private val value: T) {
    override fun toString(): String = "[redacted]"

    fun reveal(): T = value
}
