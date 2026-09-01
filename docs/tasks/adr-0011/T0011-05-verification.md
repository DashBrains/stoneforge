# T0011-05 — Verification (TOP-01…06)

| Field | Value |
| --- | --- |
| ADR | [0011 — Production topology profiles](../../adr/0011-production-topology-profiles.md) |
| Decision package | [Production topology](../../decisions/0011-production-topology-decision-package.md) §11 |
| Bundle | C1 |
| Type | Verification |
| Status | Not Started |
| Depends on | T0011-01, T0011-02, T0011-03, T0011-04, T0012-02 |

## Scope

Implement and execute `TOP-01` through `TOP-06`: zone-loss quorum retention, invalid-label admission behavior, repair target eligibility, bootstrap/join topology validation, safe migration under crash/retry, and foreground-load repair/drain guardrails.

## Acceptance criteria

- [ ] Every row executed with retained labels, descriptors/configs, traces, metrics, and checksums.
- [ ] Results recorded in ADR 0011's evidence ledger.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Production topology §11](../../decisions/0011-production-topology-decision-package.md). |
