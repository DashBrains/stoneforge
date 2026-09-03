package com.dashbrains.stoneforge.observability

import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.data.StatusData
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Proves the OpenTelemetry facade actually produces real spans through a real SDK
 * (an in-memory exporter, not a mock of our own code) and that [LogContext] can
 * correlate a log line to the span active at the time — the concrete evidence T0001-06
 * originally lacked: SLF4J-only structured logging with no tracer, span, or
 * log/trace-correlation mechanism at all.
 */
class TracingSmokeTest {

    private fun withTestSdk(block: (InMemorySpanExporter) -> Unit) {
        val exporter = InMemorySpanExporter.create()
        val sdk = OpenTelemetrySdk.builder()
            .setTracerProvider(
                SdkTracerProvider.builder()
                    .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                    .build(),
            )
            .build()
        val previous = Tracing.openTelemetry
        Tracing.openTelemetry = sdk
        try {
            block(exporter)
        } finally {
            Tracing.openTelemetry = previous
        }
    }

    @Test
    fun `withSpan produces a real span through the OpenTelemetry SDK`() {
        withTestSdk { exporter ->
            Tracing.withSpan("test-operation") { span ->
                span.setAttribute("test.attribute", "value")
            }

            val spans = exporter.finishedSpanItems
            assertEquals(1, spans.size)
            assertEquals("test-operation", spans.single().name)
            assertEquals("value", spans.single().attributes.get(io.opentelemetry.api.common.AttributeKey.stringKey("test.attribute")))
        }
    }

    @Test
    fun `withSpan records the exception, marks the span an error, and still ends it before rethrowing`() {
        withTestSdk { exporter ->
            assertFailsWith<IllegalStateException> {
                Tracing.withSpan("failing-operation") {
                    error("boom")
                }
            }

            val span = exporter.finishedSpanItems.single()
            assertEquals(StatusData.error().statusCode, span.status.statusCode)
            assertTrue(span.events.any { it.name == "exception" }, "expected the exception to be recorded as a span event")
        }
    }

    @Test
    fun `a log line inside withSpan can be correlated to the active span's trace and span ids`() {
        withTestSdk { exporter ->
            var fieldsInsideSpan: List<Pair<String, String>> = emptyList()
            Tracing.withSpan("correlated-operation") {
                fieldsInsideSpan = LogContext.currentTraceFields()
            }
            val fieldsOutsideSpan = LogContext.currentTraceFields()

            val finishedSpan = exporter.finishedSpanItems.single()
            assertEquals(
                mapOf(LogContext.TRACE_ID to finishedSpan.traceId, LogContext.SPAN_ID to finishedSpan.spanId),
                fieldsInsideSpan.toMap(),
            )
            assertTrue(fieldsOutsideSpan.isEmpty(), "expected no trace fields once outside any span")
        }
    }
}
