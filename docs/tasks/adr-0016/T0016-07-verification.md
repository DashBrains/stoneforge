# T0016-07 — Verification (RLP limits rows)

| Field | Value |
| --- | --- |
| ADR | [0016 — Resource limits and admission contract](../../adr/0016-resource-limits-and-admission-contract.md) |
| Decision package | [Retention, limits, and admission](../../decisions/0007-0016-retention-limits-decision-package.md) §11 |
| Bundle | A3 |
| Type | Verification |
| Status | Not Started |
| Depends on | T0016-01, T0016-02, T0016-03, T0016-04, T0016-05, T0016-06 |

## Scope

Implement and execute the limits-specific rows of the P0 verification specification: `RLP-P0-07`, `09`, `10`, `11`, `12`.

## Acceptance criteria

- [ ] Every listed row executed at one-below/exact/one-above every boundary, plus framing/compression expansion cases.
- [ ] `RLP-P0-11` retains amplification and tail-latency measurements, not only accepted-request throughput.
- [ ] Results recorded in ADR 0016's evidence ledger; feeds T0013-01's benchmark harness as an input dependency.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Retention, limits, and admission §11](../../decisions/0007-0016-retention-limits-decision-package.md). |
