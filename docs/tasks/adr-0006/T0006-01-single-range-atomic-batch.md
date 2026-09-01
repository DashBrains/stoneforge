# T0006-01 — Single-range atomic batch

| Field | Value |
| --- | --- |
| ADR | [0006 — Transaction scope](../../adr/0006-transaction-scope.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Not Started |
| Depends on | T0002-02, T0004-02 |

## Scope

Implement `Put`, `Delete`, `CompareAndSet`, and `WriteBatch` as single-range operations that execute deterministically in request order and commit atomically as one Raft command, per ADR 0006 and [key model and consistency](../../architecture/01-key-model-and-consistency.md).

## Acceptance criteria

- [ ] A batch is rejected before proposal if any key lies outside the addressed range.
- [ ] A failed compare-and-set predicate inside a batch returns `CONDITION_FAILED` and applies no mutation in the batch.
- [ ] Batch operations execute in request order and are visible atomically through T0004-02's apply boundary.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0006 and [key model and consistency](../../architecture/01-key-model-and-consistency.md). |
