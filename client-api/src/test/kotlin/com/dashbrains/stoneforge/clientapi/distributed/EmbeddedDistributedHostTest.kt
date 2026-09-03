package com.dashbrains.stoneforge.clientapi.distributed

import com.dashbrains.stoneforge.observability.Tracing
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.sdk.OpenTelemetrySdk
import java.net.InetSocketAddress
import java.nio.file.Files
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class EmbeddedDistributedHostTest {

    private fun validBudgets() = ExecutorBudgets(
        raftTickThreads = 1,
        applyThreads = 1,
        snapshotThreads = 1,
        compactionCoordinationThreads = 1,
        rpcThreads = 1,
    )

    private fun configFor(dataDir: java.nio.file.Path, openTelemetry: OpenTelemetry = OpenTelemetry.noop()) =
        EmbeddedDistributedHostConfig(
            identity = NodeIdentity(nodeId = "node-a", clusterId = "cluster-1"),
            dataDir = dataDir,
            executorBudgets = validBudgets(),
            listeners = NetworkListeners(
                peerAddress = InetSocketAddress("localhost", 0),
                clientAddress = InetSocketAddress("localhost", 0),
            ),
            credentialRotation = CredentialRotationCallback { },
            fatalErrorReporter = FatalErrorReporter { },
            observability = ObservabilityHooks(metricsSink = MetricsSink { _, _ -> }, openTelemetry = openTelemetry),
            shutdownDeadline = ShutdownDeadline(Duration.ofSeconds(30)),
        )

    @Test
    fun `start acquires a real exclusive data-directory lock and composes a router`() {
        val dataDir = Files.createTempDirectory("stoneforge-embedded-distributed-host-test").resolve("data")
        val host = EmbeddedDistributedHost.start(configFor(dataDir))
        try {
            assertTrue(Files.exists(dataDir.resolve("LOCK")), "expected an exclusive lock file in the data directory")
            assertEquals(HostState.RUNNING, host.state)
            assertEquals("PlaceholderRangeRouter", host.router::class.simpleName)

            assertFailsWith<IllegalStateException> {
                EmbeddedDistributedHost.start(configFor(dataDir))
            }
        } finally {
            host.close()
        }
    }

    @Test
    fun `close releases the lock, reports a clean shutdown, and is idempotent`() {
        val dataDir = Files.createTempDirectory("stoneforge-embedded-distributed-host-test").resolve("data")
        val host = EmbeddedDistributedHost.start(configFor(dataDir))

        val result = host.close()
        assertTrue(result.cleanShutdown)
        assertEquals(HostState.CLOSED, host.state)

        val reopened = EmbeddedDistributedHost.start(configFor(dataDir))
        try {
            assertEquals(HostState.RUNNING, reopened.state)
        } finally {
            reopened.close()
        }

        val secondClose = host.close()
        assertTrue(secondClose.cleanShutdown)
        assertEquals("already closed", secondClose.detail)
    }

    @Test
    fun `start installs the host-supplied OpenTelemetry SDK as the process-wide tracer`() {
        val dataDir = Files.createTempDirectory("stoneforge-embedded-distributed-host-test").resolve("data")
        val sdk = OpenTelemetrySdk.builder().build()
        val previous = Tracing.openTelemetry
        val host = EmbeddedDistributedHost.start(configFor(dataDir, openTelemetry = sdk))
        try {
            assertEquals(sdk, Tracing.openTelemetry)
        } finally {
            host.close()
            Tracing.openTelemetry = previous
        }
    }
}
