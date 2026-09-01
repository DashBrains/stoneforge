# T0010-06 — Cancellation/abandonment + bounded cleanup

| Field | Value |
| --- | --- |
| ADR | [0010 — Backup coordination and sealed snapshots](../../adr/0010-backup-coordination-and-sealed-snapshots.md) |
| Decision package | [Sealed backup](../../decisions/0010-sealed-backup-decision-package.md) §8.4 |
| Bundle | B2 |
| Type | Build |
| Status | Not Started |
| Depends on | T0010-05 |

## Scope

Implement cancellation before `SEALED` (abandon only after barrier release/rollback with no seal records committed) and cancellation after `SEALED` (`ABANDONED`, retaining sealed cut/pins until cleanup durably proves either full deletion under policy or a complete finalized manifest).

## Acceptance criteria

- [ ] An incomplete operation is never labeled `Complete`.
- [ ] Cleanup is bounded and observable but never deletes an object/pin required by a sealed or complete restorable cut.
- [ ] Covered by `P0-BK-06`.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Sealed backup §8.4](../../decisions/0010-sealed-backup-decision-package.md). |
