package com.dashbrains.stoneforge.clientapi.distributed

import io.opentelemetry.api.OpenTelemetry
import java.net.InetSocketAddress
import java.nio.file.Path
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class EmbeddedDistributedHostConfigTest {

    private fun validBudgets() = ExecutorBudgets(
        raftTickThreads = 1,
        applyThreads = 1,
        snapshotThreads = 1,
        compactionCoordinationThreads = 1,
        rpcThreads = 1,
    )

    private fun noopObservability() = ObservabilityHooks(
        metricsSink = MetricsSink { _, _ -> },
        openTelemetry = OpenTelemetry.noop(),
    )

    @Test
    fun `rejects a missing mandatory safety reserve at configuration time`() {
        val error = assertFailsWith<IllegalArgumentException> {
            ExecutorBudgets(
                raftTickThreads = 1,
                applyThreads = 0,
                snapshotThreads = 1,
                compactionCoordinationThreads = 1,
                rpcThreads = 1,
            )
        }
        assertTrue(error.message!!.contains("applyThreads"), "expected the offending budget to be named: ${error.message}")
    }

    @Test
    fun `accepts budgets that meet the minimum safety reserve`() {
        val budgets = validBudgets()
        assertEquals(1, budgets.raftTickThreads)
    }

    @Test
    fun `rejects a non-positive shutdown deadline`() {
        assertFailsWith<IllegalArgumentException> { ShutdownDeadline(Duration.ZERO) }
        assertFailsWith<IllegalArgumentException> { ShutdownDeadline(Duration.ofSeconds(-1)) }
    }

    @Test
    fun `host config requires every lifecycle-ownership item explicitly`() {
        val config = EmbeddedDistributedHostConfig(
            identity = NodeIdentity(nodeId = "node-a", clusterId = "cluster-1"),
            dataDir = Path.of("/tmp/stoneforge-host-config-test"),
            executorBudgets = validBudgets(),
            listeners = NetworkListeners(
                peerAddress = InetSocketAddress("localhost", 0),
                clientAddress = InetSocketAddress("localhost", 0),
            ),
            credentialRotation = CredentialRotationCallback { },
            fatalErrorReporter = FatalErrorReporter { },
            observability = noopObservability(),
            shutdownDeadline = ShutdownDeadline(Duration.ofSeconds(30)),
        )

        assertEquals("node-a", config.identity.nodeId)
        assertEquals("cluster-1", config.identity.clusterId)
        assertEquals(Duration.ofSeconds(30), config.shutdownDeadline.deadline)
    }
}
