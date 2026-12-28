package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.storage.KeyRange
import io.microraft.RaftConfig
import io.microraft.executor.RaftNodeExecutor
import io.opentelemetry.api.OpenTelemetry
import java.time.Clock
import java.util.Random

internal data class ReplicaConfig(
    val nodeId: String,
    /** The founders assigned to this range. The database says it for a range that a split created or that this node got later. */
    val founders: Set<String>,
    /** The range as this node opens it. A split can move its end later. */
    val range: KeyRange,
    val raft: RaftConfig = RaftConfig.newBuilder().setTransferSnapshotsFromFollowersEnabled(false).build(),
    /** A message to a node that is too far behind ends with the entry that brings its data to this size. */
    val maxDataPartBytes: Int = 1024 * 1024,
    /** A message with log entries ends with the entry that brings it to this size. */
    val maxLogBatchBytes: Int = 1024 * 1024,
    /** How many voters the range has when it is complete. */
    val voterCount: Int = founders.size,
) {
    init {
        require(maxDataPartBytes > 0) { "a data part needs a positive size, got $maxDataPartBytes" }
        require(maxLogBatchBytes > 0) { "a log batch needs a positive size, got $maxLogBatchBytes" }
        require(!raft.isTransferSnapshotsFromFollowersEnabled) { "data is fetched from one node, so disable transfers from followers" }
    }
}

/**
 * What the host supplies so that a replica starts no threads and reads no clock of its own.
 *
 * [executor] must run one task at a time. When the database fails, the replica stops, fails every
 * waiting call and rethrows the failure from the task, so the executor must survive that.
 */
internal class ReplicaRuntime(
    val executor: RaftNodeExecutor,
    val transport: ReplicaTransport,
    val clock: Clock,
    val random: Random,
    /** Returns the nodes that have reported this range with this end, so they have applied all of its splits. */
    val holdersUpToEndOf: (KeyRange) -> Set<String> = { emptySet() },
    val openTelemetry: OpenTelemetry = OpenTelemetry.noop(),
    /** Ends the [executor] after its last task, because the node has deleted the replica. */
    val release: () -> Unit = {},
)
