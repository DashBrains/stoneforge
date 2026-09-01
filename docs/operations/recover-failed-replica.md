# Recover a failed data replica

> **Status: runbook design — not yet implemented.** Automatic repair and its administrative controls are planned, not available in the current prototype.

Use this runbook after a node or range replica is suspected failed, corrupt, or permanently inaccessible. The goal is to restore redundancy without losing the last good copy or turning an outage into a split-brain event.

## Immediate actions

1. Page the on-call when a range is under-replicated or reports checksum corruption. Record the cluster ID, restore epoch, range ID, descriptor generation, voter set, leader, committed/applied indices, and recent operation IDs.
2. Determine whether the range has a write quorum. If it does not, reject writes and escalate; do not force a leader or manufacture a new replica from an unverified disk.
3. Preserve the failed node's disk and logs read-only where feasible. Do not delete its data, reuse its node ID, or issue a replacement certificate yet.
4. Check whether the outage is a network, process, storage, certificate, or topology issue. A reachable but unhealthy replica may recover without membership replacement.

## Eligibility for automated repair

The planned controller may repair only when metadata has quorum, a healthy source is available, a distinct-failure-domain target has enough reserve, no restore or conflicting drain is running, and the range still has a valid consensus configuration. It waits through a confirmation window and records observations before it acts. If any condition is false, it records `NeedsOperator` with the reason.

For an RF=3 range, loss of one voter normally leaves two voters and allows a safe replacement. Loss of two voters does not: the remaining replica is not automatically authoritative. Move to [metadata quorum recovery](recover-metadata-quorum.md) only if metadata itself is affected; otherwise use the backup/recovery decision path below.

## Planned repair workflow

1. Mark the replica `Failed` or `Corrupt` in metadata with evidence; this is not the same as deleting it.
2. Select an eligible target in the required distinct verified zone and create a durable transition ID plus fenced repair operation. Record expected descriptor generation, routing epoch, committed configuration identity, and operation fencing token; do not use topology labels or metadata intent alone as authority.
3. Add the target as a non-serving learner. Transfer a snapshot from a validated assigned source, verify chunk and final-state checksums, then stream the log through the required committed index. Peer delivery validates cluster/restore/node/assignment identity and the transition/configuration fence; a stale routing hint alone is not grounds to discard valid catch-up traffic.
4. Confirm the learner's cluster ID, restore epoch, range ID, configuration identity, state-machine checksum, and applied index. Publish learner, joint, and final descriptor phases only after their matching committed Raft configurations, then promote through joint consensus.
5. Commit and publish the final voter configuration, create the durable local removal fence, then tombstone the old replica identity for that range. Preserve the operation record, phase/fence evidence, and backup-pin checks.
6. Observe the range at its intended RF and stable leadership for the configured soak period before closing the incident.

Never remove the failed voter first merely to make the descriptor look tidy. Never accept a snapshot whose source or checksum validation failed. Never let retries create multiple active target learners for the same repair operation.

## Manual intervention and restoration

If the source is corrupt, the range lacks quorum, or all candidates violate placement, stop automatic actions. Validate independently stored backups and restore into a fenced recovery process; do not copy files from the only survivor over production state. A point-in-time restore may lose writes after its recovery point objective. Obtain incident approval for that explicit data-loss boundary.

If the node later returns, it must present its existing node identity and current epoch. It may rejoin only after the control plane decides it is still a valid member; a tombstoned identity is not revived by restarting the process.

## Closure criteria

Close only after a healthy, verified RF is committed; required anti-affinity is restored; repair metrics show no active copy or repeated failure; alert state is clear; and the incident record includes cause, evidence, operation ID, bytes transferred, duration, and any SLO exception. See [Failure scenarios](../architecture/10-failure-scenarios.md) and the [fault-injection plan](../testing/fault-injection-plan.md).
