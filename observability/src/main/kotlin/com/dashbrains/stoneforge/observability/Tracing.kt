package com.dashbrains.stoneforge.observability

import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.api.trace.Tracer

/**
 * Tracing facade, mirroring SLF4J's own facade-only pattern in this module: every
 * consumer gets the OpenTelemetry API types (Tracer/Span) through `observability`, but
 * [openTelemetry] defaults to a no-op implementation until an application edge installs
 * a real SDK — no library module is forced onto a specific tracing backend/exporter
 * before a real running process exists to configure one, exactly like Logback is only
 * bound at `standalone-node`. Deliberately a settable var, not `GlobalOpenTelemetry.set`
 * (which may only be called once per JVM and throws on a second call), so tests can
 * install an in-memory SDK repeatedly without JVM-wide side effects.
 */
object Tracing {
    private const val INSTRUMENTATION_NAME = "com.dashbrains.stoneforge"

    @Volatile
    var openTelemetry: OpenTelemetry = OpenTelemetry.noop()

    fun tracer(): Tracer = openTelemetry.getTracer(INSTRUMENTATION_NAME)

    /**
     * Runs [block] inside a new span named [spanName], making it the current span for
     * the duration of the call so [LogContext.currentTraceFields] can correlate log
     * lines to it. Any exception is recorded on the span and marks it as an error
     * before propagating; the span always ends, whether [block] succeeds or throws.
     */
    inline fun <T> withSpan(spanName: String, block: (Span) -> T): T {
        val span = tracer().spanBuilder(spanName).startSpan()
        val scope = span.makeCurrent()
        try {
            return block(span)
        } catch (e: Throwable) {
            span.recordException(e)
            span.setStatus(StatusCode.ERROR, e.message ?: e::class.java.simpleName)
            throw e
        } finally {
            scope.close()
            span.end()
        }
    }
}
