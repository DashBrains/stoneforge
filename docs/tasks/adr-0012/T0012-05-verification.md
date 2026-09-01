# T0012-05 — Verification (P0-TR-01,02,04,05,06)

| Field | Value |
| --- | --- |
| ADR | [0012 — Reconfiguration publication and fencing](../../adr/0012-reconfiguration-publication-and-fencing.md) |
| Decision package | [Transition and routing epochs](../../decisions/0012-0009-transition-epoch-decision-package.md) §11 |
| Bundle | B1 |
| Type | Verification |
| Status | Not Started |
| Depends on | T0012-01, T0012-02, T0012-03, T0012-04 |

## Scope

Implement and execute the reconfiguration-publication-specific rows: `P0-TR-01` (phase publication ordering), `02` (matching-generation meaning), `04` (removed-replica fencing), `05` (crash-recovery reconciliation), `06` (single-unfinalized-transition invariant).

## Acceptance criteria

- [ ] Every row executed with retained system/range logs, committed/applied configuration traces, and directory transaction/audit records.
- [ ] Results recorded in ADR 0012's evidence ledger.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Transition and routing epochs §11](../../decisions/0012-0009-transition-epoch-decision-package.md). |
