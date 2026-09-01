# T0007-03 — Replicated GC

| Field | Value |
| --- | --- |
| ADR | [0007 — Idempotency retention and garbage collection](../../adr/0007-idempotency-retention-and-garbage-collection.md) |
| Decision package | [Retention, limits, and admission](../../decisions/0007-0016-retention-limits-decision-package.md) §8 |
| Bundle | A3 |
| Type | Build |
| Status | Not Started |
| Depends on | T0007-01 |

## Scope

Implement replicated GC as a normal committed control transition: advance a per-scope retention floor/high-water/tombstone state, with the floor advance, permitted result-record deletions, GC progress, and affected response metadata all persisted in the same atomic state-machine write as ordinary apply.

## Acceptance criteria

- [ ] GC never deletes proof outside a committed, replicated decision — no local-only deletion.
- [ ] Leader change, restart, or log replay cannot resurrect deleted proof inconsistently or delete proof ahead of the committed watermark.
- [ ] The exact horizon policy/duration is explicitly left unselected by this task (mechanism only, per the decision package's own scope).

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Retention, limits, and admission §8](../../decisions/0007-0016-retention-limits-decision-package.md). |
