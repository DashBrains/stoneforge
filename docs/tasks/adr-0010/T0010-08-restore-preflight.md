# T0010-08 — Restore preflight + closure-proof validation

| Field | Value |
| --- | --- |
| ADR | [0010 — Backup coordination and sealed snapshots](../../adr/0010-backup-coordination-and-sealed-snapshots.md) |
| Decision package | [Sealed backup](../../decisions/0010-sealed-backup-decision-package.md) §8.5 "Rotation and restore proof" |
| Bundle | B2 |
| Type | Build |
| Status | Not Started |
| Depends on | T0010-05 |

## Scope

Implement the restore proof: `Complete.manifest_digest` authenticates one `(cluster_id, restore_epoch, descriptor_cut_digest)` and a complete one-to-one set of sealed `(range_id, descriptor_generation, applied_index, applied_term, snapshot_id, manifest_digest, object_digest_set)` records. Restore validates this closure before writes reopen, restoring metadata from the exact cut and exactly those range snapshots.

## Acceptance criteria

- [ ] A split after release cannot substitute children for the original parent cut during restore.
- [ ] Restore is serialized by the same coordinator lease/barrier and is never applied in-place over a source cut.
- [ ] Covered by `P0-BK-08`.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Sealed backup §8.5](../../decisions/0010-sealed-backup-decision-package.md). |
