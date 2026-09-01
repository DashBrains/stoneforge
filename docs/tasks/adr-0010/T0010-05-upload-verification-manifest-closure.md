# T0010-05 — Upload, verification, manifest closure

| Field | Value |
| --- | --- |
| ADR | [0010 — Backup coordination and sealed snapshots](../../adr/0010-backup-coordination-and-sealed-snapshots.md) |
| Decision package | [Sealed backup](../../decisions/0010-sealed-backup-decision-package.md) §8.4 |
| Bundle | B2 |
| Type | Build |
| Status | Not Started |
| Depends on | T0010-03 |

## Scope

Implement idempotent, fenced upload workers using object names derived from `(cluster_id, restore_epoch, backup_id, range_id, snapshot_id, object digest)`, independent-read verification, coordinator resume via a higher fencing token, and atomic `Complete` transition only after every listed object is verified and its digest set closes over the manifest.

## Acceptance criteria

- [ ] `Complete` is impossible without every referenced object independently verified.
- [ ] A stale worker token cannot mutate operation state after a coordinator resume with a higher token.
- [ ] Covered by `P0-BK-04` and `P0-BK-05`.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Sealed backup §8.4](../../decisions/0010-sealed-backup-decision-package.md). |
