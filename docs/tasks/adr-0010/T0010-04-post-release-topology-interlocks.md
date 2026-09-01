# T0010-04 — Post-release topology interlocks

| Field | Value |
| --- | --- |
| ADR | [0010 — Backup coordination and sealed snapshots](../../adr/0010-backup-coordination-and-sealed-snapshots.md) |
| Decision package | [Sealed backup](../../decisions/0010-sealed-backup-decision-package.md) §8.3 |
| Bundle | B2 |
| Type | Build |
| Status | Not Started |
| Depends on | T0010-03, T0012-02 |

## Scope

Implement the required interlocks between an active `BackupPin` and later topology changes: split retains the parent pin/snapshot until cleanup proves safe (restore uses the original parent, not successor snapshots, via T0002-05's split protocol); move/repair/drain/replica-deletion check active pins before deleting local artifacts or truncating required logs; parent retirement cannot collect pinned snapshots/manifests.

## Acceptance criteria

- [ ] This is the mechanism proving the decisive test case: split parent, release barrier, split before upload completes — original cut restores exactly.
- [ ] No topology workflow deletes an artifact a `BackupPin` still protects.
- [ ] Covered by `P0-BK-03` (the decisive case).

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Sealed backup §8.3](../../decisions/0010-sealed-backup-decision-package.md). |
