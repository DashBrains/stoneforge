# Failure scenarios and safety responses

> **Status: design target — not yet implemented.** This table defines expected future behavior and operational intent; it is not a claim about the present single-process prototype.

Stoneforge favors a temporary reduction in availability over acknowledgement of an uncommitted write or automatic destruction of the last good copy. The [metadata range](06-control-plane.md) fences membership and recovery actions; data ranges use quorum replication as described in [Replication and repair](07-replication-and-repair.md).

| Scenario | Expected automatic response | Safety boundary | Operator escalation |
| --- | --- | --- | --- |
| One data voter unavailable | Mark suspect after confirmation; add a learner only when placement and budgets allow. | Never remove the old voter before a replacement commits. | If repair cannot start or complete within the target window. |
| Data leader crash | Remaining quorum elects a leader; retries within the retained horizon resolve by request ID. | No acknowledged write is lost; an in-flight unknown outcome is never silently resubmitted as new after its idempotency proof expires. | If no write quorum remains. |
| Metadata follower loss | Alert and continue with quorum; schedule replacement conservatively. | Metadata changes still require quorum. | Replace promptly if fault-domain redundancy is violated. |
| Metadata quorum loss | Reject metadata mutations and linearizable routing changes; preserve disks and logs. | Do not force-elect, bootstrap a new cluster, or edit consensus state in place. | Follow [metadata quorum recovery](../operations/recover-metadata-quorum.md). |
| Network partition | Each consensus group serves only a partition with quorum. | Minority side cannot accept writes or membership changes. | Investigate topology and prevent split-brain recovery actions. |
| Corrupt replica / checksum failure | Quarantine the replica and source repair from a separately validated copy. | Never propagate a snapshot that fails verification. | If no independently valid quorum/copy remains. |
| Full or slow disk | Apply admission controls, throttle repair, and alert before exhaustion. | Do not start a copy without reserve; do not delete snapshots that are needed for recovery. | Add capacity or drain the node. |
| Bad binary/config rollout | Stop rollout, isolate affected nodes, and roll back only across compatible state. | No downgrade across an irreversible format or protocol floor. | Use [upgrade and rollback](../operations/upgrade-and-rollback.md). |
| Credential compromise | Revoke/rotate trust material, fence identities as needed, retain audit evidence. | A restored or replaced identity must not reuse stale authority. | Assess whether quorum/recovery requires controlled replacement. |
| Site loss | Continue only if each affected quorum retains a surviving majority. | Do not claim disaster recovery without a validated backup and epoch fence. | Use [backup and restore](../operations/backup-and-restore.md). |

## Failure detector discipline

Heartbeat loss is evidence, not proof of permanent data loss. A detector uses timeout plus peer probes and records observations before automated repair begins. A flaky node is rate-limited through backoff and may be placed in `Maintenance` by an operator. The controller must publish why it did not act: missing metadata quorum, no eligible target, insufficient capacity, active drain, failed validation, or a guardrail pause.

## Degraded-mode promises

A data range with a quorum can keep serving linearizable reads and writes. A range without a write quorum rejects writes rather than accepting divergent histories. Explicit stale reads may be available from a healthy follower when configured, but responses disclose their applied revision and must not be used for coordination decisions. Metadata quorum loss blocks administrative changes, new range assignments, and automatic repair; cached descriptors remain advisory only.

## Incident evidence

Before destructive recovery, capture cluster ID, restore epoch, metadata quorum state, range configurations and committed indices, node IDs/certificate identities, disk and checksum results, recent leader changes, operation records, and backup manifest digests. Keep original disks read-only where possible. Do not delete a failed replica, run filesystem repair, or initialize a new metadata group until the recovery decision is reviewed.

## Testing requirement

Every automatic response above requires a deterministic fault-injection test and an assertion of its safety boundary before implementation is considered complete. The planned coverage is tracked in [Fault injection plan](../testing/fault-injection-plan.md) and [Correctness matrix](../testing/correctness-matrix.md).
