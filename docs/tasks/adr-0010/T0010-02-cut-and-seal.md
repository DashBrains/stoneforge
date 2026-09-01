# T0010-02 — Cut + seal

| Field | Value |
| --- | --- |
| ADR | [0010 — Backup coordination and sealed snapshots](../../adr/0010-backup-coordination-and-sealed-snapshots.md) |
| Decision package | [Sealed backup](../../decisions/0010-sealed-backup-decision-package.md) §8.2 steps 1–2 |
| Bundle | B2 |
| Type | Build |
| Status | Not Started |
| Depends on | T0010-01, T0004-04 |

## Scope

Implement the `CUTTING` and `SEALING` phases: commit a metadata barrier transaction capturing the complete descriptor set and topology-generation/epoch view; for every descriptor in the cut, `SealBackupRange` creates an immutable snapshot at a known applied index, validates identity/bounds/configuration, and durably creates a `BackupPin` over its manifest/checkpoint files.

## Acceptance criteria

- [ ] The barrier transaction captures the complete descriptor cut atomically — no partial view.
- [ ] Each range's seal acknowledgement includes `(snapshot_id, applied_index, applied_term, manifest digest, pin_id, object list digest)`.
- [ ] Missing, duplicate, mismatched, or stale acknowledgements leave the operation `SEALING`, never advance to `SEALED`.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Sealed backup §8.2](../../decisions/0010-sealed-backup-decision-package.md). |
