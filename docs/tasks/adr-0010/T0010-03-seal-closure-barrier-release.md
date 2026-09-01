# T0010-03 — Seal closure + barrier release

| Field | Value |
| --- | --- |
| ADR | [0010 — Backup coordination and sealed snapshots](../../adr/0010-backup-coordination-and-sealed-snapshots.md) |
| Decision package | [Sealed backup](../../decisions/0010-sealed-backup-decision-package.md) §8.2 steps 3–4 |
| Bundle | B2 |
| Type | Build |
| Status | Not Started |
| Depends on | T0010-02 |

## Scope

Implement the exact early-release condition: commit `SEALED` in one metadata transaction with the complete immutable seal set and pin identities, then — only after that commit succeeds — remove the topology barrier in the same or next conditional transition, with the release audit referencing the sealed-cut digest.

## Acceptance criteria

- [ ] No upload progress, range-leader promise, or object-store acknowledgement substitutes for a locally durable seal+pin as the release condition.
- [ ] Barrier release audit record references the sealed-cut digest.
- [ ] Covered by `P0-BK-01` (split immediately before cut, during sealing, and after all seals but before release).

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Sealed backup §8.2](../../decisions/0010-sealed-backup-decision-package.md). |
