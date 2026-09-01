# T0007-05 — Split handoff

| Field | Value |
| --- | --- |
| ADR | [0007 — Idempotency retention and garbage collection](../../adr/0007-idempotency-retention-and-garbage-collection.md) |
| Decision package | [Retention, limits, and admission](../../decisions/0007-0016-retention-limits-decision-package.md) §8 |
| Bundle | A3 |
| Type | Build |
| Status | Not Started |
| Depends on | T0007-01, T0002-05 |

## Scope

Partition each retained record by the mutation's single-range key at the split fence checkpoint, so exactly one child owns or can resolve every retained identity needed by the keys it inherits, per ADR 0007 invariant 5. The parent retains redirect/tombstone information until normal lifecycle cleanup cannot affect retry routing.

## Acceptance criteria

- [ ] After a split, exactly one child resolves any given retained identity — no duplicate or orphaned record.
- [ ] A retry that races the split (arrives during fence/cutover) resolves correctly on either the parent or the correct child.
- [ ] Wired to T0002-05's split protocol as its consumer, not a reimplementation of split mechanics.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Retention, limits, and admission §8](../../decisions/0007-0016-retention-limits-decision-package.md). |
