# T0010-07 — Key/credential rotation during pin lifetime

| Field | Value |
| --- | --- |
| ADR | [0010 — Backup coordination and sealed snapshots](../../adr/0010-backup-coordination-and-sealed-snapshots.md) |
| Decision package | [Sealed backup](../../decisions/0010-sealed-backup-decision-package.md) §8.5 |
| Bundle | B2 |
| Type | Build |
| Status | Not Started |
| Depends on | T0010-02, T0015-06 |

## Scope

Ensure pinned object metadata references a versioned encryption-key identifier and credential policy, never secrets; key rotation either retains decrypt capability for every referenced key through the retention period or performs verified copy/re-encryption before retiring the old object/key identity.

## Acceptance criteria

- [ ] No key or credential material appears in logs or records — only reference/version identifiers.
- [ ] Resume/restore retains an authorized decrypt/read path for every retained object through a rotation.
- [ ] Reuses T0015-06's rotation-overlap pattern rather than a separate mechanism.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Sealed backup §8.5](../../decisions/0010-sealed-backup-decision-package.md). |
