# T0007-06 — Retained-proof pressure handling

| Field | Value |
| --- | --- |
| ADR | [0007 — Idempotency retention and garbage collection](../../adr/0007-idempotency-retention-and-garbage-collection.md) |
| Decision package | [Retention, limits, and admission](../../decisions/0007-0016-retention-limits-decision-package.md) §8 |
| Bundle | A3 |
| Type | Build |
| Status | Not Started |
| Depends on | T0007-03, T0016-05 |

## Scope

Implement the proposed `IDEMPOTENCY_RETENTION_PRESSURE` condition: when ledger capacity approaches its limit or GC cannot advance, the range stops admitting new idempotent mutations while preserving existing proof — never reclassified as ordinary temporary overload (`RETRY_LATER`) or a permanent request-shape violation.

## Acceptance criteria

- [ ] Retained-proof pressure is observably distinct from both `RETRY_LATER` and `RESOURCE_LIMIT_EXCEEDED` in tests and telemetry.
- [ ] No proof is deleted early to relieve pressure.
- [ ] Consumes T0016-05's shared pressure-classification taxonomy rather than defining its own.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Retention, limits, and admission §8](../../decisions/0007-0016-retention-limits-decision-package.md); resolves the round-10 cross-ADR pressure-taxonomy finding. |
