# T0009-04 — Verification (P0-TR-03,07,08)

| Field | Value |
| --- | --- |
| ADR | [0009 — Routing epoch allocation](../../adr/0009-routing-epoch-allocation.md) |
| Decision package | [Transition and routing epochs](../../decisions/0012-0009-transition-epoch-decision-package.md) §11 |
| Bundle | B1 |
| Type | Verification |
| Status | Not Started |
| Depends on | T0009-01, T0009-02, T0009-03 |

## Scope

Implement and execute the epoch-allocation-specific rows: `P0-TR-03` (concurrent/atomic multi-descriptor publication under metadata-leader kill), `07` (restore/overflow), `08` (sustained churn performance, recorded against the [performance methodology](../../testing/performance-methodology.md), not an invented threshold).

## Acceptance criteria

- [ ] Every row executed with retained metadata transaction/audit records and performance traces.
- [ ] `P0-TR-08` results are compared against the reference-topology SLO defined in the performance methodology's control-plane churn workload, per ADR 0009's own required verification.
- [ ] Results recorded in ADR 0009's evidence ledger.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Transition and routing epochs §11](../../decisions/0012-0009-transition-epoch-decision-package.md). |
