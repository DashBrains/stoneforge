# T0016-04 — Permanent-limit error contract

| Field | Value |
| --- | --- |
| ADR | [0016 — Resource limits and admission contract](../../adr/0016-resource-limits-and-admission-contract.md) |
| Decision package | [Retention, limits, and admission](../../decisions/0007-0016-retention-limits-decision-package.md) §8; [error model](../../api/error-model.md) |
| Bundle | A3 |
| Type | Build |
| Status | Not Started |
| Depends on | T0016-02 |

## Scope

Implement the candidate `RESOURCE_LIMIT_EXCEEDED` reason (gRPC `INVALID_ARGUMENT`) with machine-readable dimension/measurement metadata; unchanged input is never retried. Split guidance is emitted only for a documented operation whose atomicity and semantics survive the split.

## Acceptance criteria

- [ ] A permanent violation never returns `RETRY_LATER`.
- [ ] Error metadata identifies which dimension/limit was violated.
- [ ] Split guidance, where offered, is proven to preserve atomicity for that specific operation type — not offered generically.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Retention, limits, and admission §8](../../decisions/0007-0016-retention-limits-decision-package.md) and `api/error-model.md`. |
