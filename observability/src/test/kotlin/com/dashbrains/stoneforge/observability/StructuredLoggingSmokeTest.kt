package com.dashbrains.stoneforge.observability

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.AppenderBase
import ch.qos.logback.core.Context
import net.logstash.logback.encoder.LogstashEncoder
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Proves the SLF4J -> Logback -> JSON encoder pipeline this module's dependency
 * declaration enables actually emits structured output — not just that the
 * dependencies resolve. Only this test module pulls in the concrete Logback/encoder
 * backend; production modules depend on the SLF4J facade only (see build.gradle.kts).
 */
private class CapturingAppender(context: Context) : AppenderBase<ILoggingEvent>() {
    private val encoder = LogstashEncoder().apply {
        this.context = context
        start()
    }
    val captured = mutableListOf<String>()

    init {
        this.context = context
    }

    override fun append(event: ILoggingEvent) {
        captured += String(encoder.encode(event))
    }
}

class StructuredLoggingSmokeTest {
    @Test
    fun `withContext produces structured JSON output carrying correlation fields, then clears them`() {
        val logger = LoggerFactory.getLogger("structured-logging-smoke-test") as Logger
        val appender = CapturingAppender(logger.loggerContext).apply { start() }
        logger.addAppender(appender)
        logger.level = Level.INFO

        LogContext.withContext(
            LogContext.REQUEST_ID to "req-1",
            LogContext.RANGE_ID to "range-1",
        ) {
            logger.info("test event")
        }

        logger.detachAppender(appender)

        assertTrue(appender.captured.isNotEmpty(), "expected at least one captured log line")
        val json = appender.captured.single()
        assertContains(json, "\"message\":\"test event\"")
        assertContains(json, "\"requestId\":\"req-1\"")
        assertContains(json, "\"rangeId\":\"range-1\"")

        assertNull(MDC.get(LogContext.REQUEST_ID), "MDC must not leak past the withContext scope")
        assertNull(MDC.get(LogContext.RANGE_ID), "MDC must not leak past the withContext scope")
    }

    @Test
    fun `Redacted never reveals its wrapped value via toString, only through the deliberate reveal call`() {
        val secret = Redacted("super-secret-credential")
        assertFalse(secret.toString().contains("super-secret-credential"))
        assertContains(secret.toString(), "redacted")
        assertEquals("super-secret-credential", secret.reveal())
    }
}
