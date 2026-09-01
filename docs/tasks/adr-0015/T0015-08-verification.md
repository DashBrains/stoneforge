# T0015-08 — Verification (BA-P0-01…12)

| Field | Value |
| --- | --- |
| ADR | [0015 — Bootstrap discovery and authentication](../../adr/0015-bootstrap-discovery-and-authentication.md) |
| Decision package | [Bootstrap authority](../../decisions/0015-bootstrap-authority-decision-package.md) §11 |
| Bundle | A1 |
| Type | Verification |
| Status | Not Started |
| Depends on | T0015-01, T0015-02, T0015-03, T0015-04, T0015-05, T0015-06, T0015-07 |

## Scope

Implement and execute the full P0 verification specification `BA-P0-01` through `BA-P0-12` from the decision package, retaining all required artifacts (source/build version, CA/token configuration, topology, seed, request/enrollment IDs, authority records, audit log, fault trace, node directories/checksums).

## Acceptance criteria

- [ ] Every row `BA-P0-01`–`BA-P0-12` is executed with 100 deterministic repetitions per supported topology plus the required seeded fault campaign.
- [ ] Any failure stops the campaign and preserves artifacts rather than retrying into a pass.
- [ ] Results recorded in ADR 0015's evidence ledger, moving each row from `planned` toward `passing` or an approved `not-applicable`.
- [ ] Completing this task is a precondition for requesting ADR 0015's Gate-B independent evidence assessment — it does not itself constitute that assessment.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Bootstrap authority §11](../../decisions/0015-bootstrap-authority-decision-package.md). |
