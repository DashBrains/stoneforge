# T0016-05 — Pressure classification

| Field | Value |
| --- | --- |
| ADR | [0016 — Resource limits and admission contract](../../adr/0016-resource-limits-and-admission-contract.md) |
| Decision package | [Retention, limits, and admission](../../decisions/0007-0016-retention-limits-decision-package.md) §8 |
| Bundle | A3 |
| Type | Build |
| Status | Not Started |
| Depends on | T0016-02, T0007-03 |

## Scope

Implement the shared three-way pressure taxonomy: temporary admission pressure (`RETRY_LATER`), permanent request-shape violation (`RESOURCE_LIMIT_EXCEEDED`), and retained-idempotency-proof pressure (`IDEMPOTENCY_RETENTION_PRESSURE`, owned by ADR 0007). ADR 0016 must not independently redefine retained-proof safety.

## Acceptance criteria

- [ ] The three outcomes are distinguishable in code, telemetry, and API responses — never collapsed into one generic overload signal.
- [ ] This task is the shared foundation T0007-06 and T0016-04 both consume.
- [ ] Covered by `RLP-P0-10`.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from the round-10 cross-ADR pressure-taxonomy finding, applied to both ADR 0007 and 0016. |
