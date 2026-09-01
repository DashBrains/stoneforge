# ADR 0010: Backup coordination and sealed snapshots

- **Status:** Proposed
- **Date:** 2026-08-29
- **Release impact:** The current full-duration topology barrier remains authoritative until this protocol is accepted and verified.

## Context

The current backup runbook safely holds a metadata topology barrier through snapshot creation, upload, and verification. This can delay splits, moves, repairs, replica reconfiguration, drains, and restore for the full backup duration. Releasing the barrier after every range has durably sealed an immutable snapshot is a promising availability improvement. Gate A selected the serialized sealed-cut correctness protocol below; its implementation and evidence remain pending.

## Gate-A selected protocol requirements

The selected Proposed protocol specifies:

1. the metadata transaction that captures the descriptor cut;
2. per-range seal acknowledgement and immutable snapshot identity;
3. durable pin ownership and the objects/files protected by each pin;
4. the exact condition for releasing the topology barrier;
5. interaction with split, move, repair, drain, restore, replica deletion, and parent retirement;
6. upload retry, coordinator crash, lease transfer, cancellation, and resume;
7. manifest closure and the atomic transition to `Complete`;
8. bounded cleanup for abandoned uploads without deleting a restorable cut;
9. encryption-key and credential rotation while objects remain pinned;
10. a restore proof showing that the original metadata cut and exact range snapshots remain complete after later topology changes; and
11. coordination of concurrent `CreateBackup` operations, explicitly choosing serialization, queuing, or a proven concurrent model with independent cuts, pins, leases, cleanup, and manifests.

**Gate-A selected direction:** adopt the proposed future protocol as a serialized durable sealed-cut workflow. One `BackupCoordinatorLease` permits one active backup; a metadata cut and barrier enter `CUTTING`, every range durably creates an immutable snapshot and `BackupPin` in `SEALING`, and the barrier releases only after one metadata `SEALED` commit closes the exact seal and pin set. Upload, verification, cancellation, recovery, and manifest closure use the same fenced operation identity; pins preserve the original cut across later topology changes. `Complete` is possible only after verified object closure. This selection does not authorize early barrier release in an implementation: the full-duration barrier remains current until Gate B evidence passes.

## Preserved current behavior

Until Gate B acceptance, the runbook's full-duration barrier, monitoring requirements, and existing backup tests remain the normative current behavior.

## Required verification

The eventual protocol requires deterministic faults around partial sealing, metadata leader loss, range leader loss, upload corruption, lease reassignment, cleanup, source-replica deletion, manifest completion, and overlapping backup requests under the selected coordination rule. A required acceptance case performs a split after safe barrier release but before upload completion and proves the original cut remains independently restorable.
