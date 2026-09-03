package com.dashbrains.stoneforge.clientapi.distributed

import io.opentelemetry.api.OpenTelemetry
import java.net.SocketAddress
import java.nio.file.Path
import java.time.Duration

/** Stable node and cluster identity — the first item ADR 0001's lifecycle-ownership list requires. */
data class NodeIdentity(val nodeId: String, val clusterId: String)

/**
 * Thread budgets an embedding host explicitly grants to each Raft-adjacent
 * responsibility. Deployment-models.md requires the embedded API to "support explicit
 * budgets and reject configurations that omit mandatory safety reserves" — a budget of
 * zero threads for, say, Raft ticks would silently starve consensus rather than fail
 * fast at configuration time, so every budget below the minimum reserve is rejected in
 * the constructor.
 */
data class ExecutorBudgets(
    val raftTickThreads: Int,
    val applyThreads: Int,
    val snapshotThreads: Int,
    val compactionCoordinationThreads: Int,
    val rpcThreads: Int,
) {
    init {
        val budgets = mapOf(
            "raftTickThreads" to raftTickThreads,
            "applyThreads" to applyThreads,
            "snapshotThreads" to snapshotThreads,
            "compactionCoordinationThreads" to compactionCoordinationThreads,
            "rpcThreads" to rpcThreads,
        )
        val belowReserve = budgets.filterValues { it < MINIMUM_SAFETY_RESERVE }
        require(belowReserve.isEmpty()) {
            "missing mandatory safety reserve (each budget must be >= $MINIMUM_SAFETY_RESERVE thread(s)): " +
                belowReserve.keys.joinToString()
        }
    }

    companion object {
        const val MINIMUM_SAFETY_RESERVE = 1
    }
}

/** Network listener addresses the host supplies or enables for peer and client traffic. */
data class NetworkListeners(val peerAddress: SocketAddress, val clientAddress: SocketAddress)

fun interface CredentialRotationCallback {
    fun onCredentialsRotated()
}

fun interface FatalErrorReporter {
    fun onFatalError(cause: Throwable)
}

fun interface MetricsSink {
    fun record(name: String, value: Double)
}

/**
 * Explicit host ownership of metrics and tracing reporting — the other half of
 * deployment-models.md's "metrics, logs, tracing, and fatal-error reporting" item.
 * Logging itself needs no separate hook here: every module already carries
 * `observability`'s `LogContext` structurally. Tracing and metrics, by contrast, have
 * no such always-present carrier — `observability.Tracing.openTelemetry` defaults to a
 * no-op SDK and stays that way until a host supplies a real one here, and
 * [metricsSink] is the only place a metric emitted by this contract's code has anywhere
 * host-specific to go. [EmbeddedDistributedHost.start] installs [openTelemetry] as the
 * process-wide tracer on start.
 */
class ObservabilityHooks(
    val metricsSink: MetricsSink,
    val openTelemetry: OpenTelemetry,
)

/** Deadline the host grants graceful shutdown before it is entitled to force-stop. */
data class ShutdownDeadline(val deadline: Duration) {
    init {
        require(!deadline.isNegative && !deadline.isZero) { "shutdown deadline must be positive, got $deadline" }
    }
}

/**
 * The explicit lifecycle-ownership contract an embedding host must fulfill to run a
 * full distributed node in-process, per ADR 0001 / deployment-models.md's "Lifecycle
 * ownership" list: stable identity, an exclusive data directory, executor budgets,
 * network listeners, credential rotation, observability (metrics/tracing) hooks,
 * fatal-error reporting, and a shutdown deadline. Every item is a required constructor
 * argument, so there is no implicit default that silently grants ownership the host
 * never explicitly accepted.
 *
 * At this foundational stage this class defines and validates the contract; a host
 * turns it into a running instance via [EmbeddedDistributedHost.start], which actually
 * acquires the data-directory lock and installs the observability hooks — wiring this
 * contract to a real Raft group, RocksDB instance, and network transport lands with
 * T0002 onward, once those modules gain real implementations behind their T0001-01
 * marker interfaces.
 */
class EmbeddedDistributedHostConfig(
    val identity: NodeIdentity,
    val dataDir: Path,
    val executorBudgets: ExecutorBudgets,
    val listeners: NetworkListeners,
    val credentialRotation: CredentialRotationCallback,
    val fatalErrorReporter: FatalErrorReporter,
    val observability: ObservabilityHooks,
    val shutdownDeadline: ShutdownDeadline,
)
