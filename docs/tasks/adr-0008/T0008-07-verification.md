# T0008-07 — Verification (AR-P0-01…12)

| Field | Value |
| --- | --- |
| ADR | [0008 — Authorization resource boundaries](../../adr/0008-authorization-resource-boundaries.md) |
| Decision package | [Authorization and replay](../../decisions/0008-0007-authorization-replay-decision-package.md) §11 |
| Bundle | A2 |
| Type | Verification |
| Status | Not Started |
| Depends on | T0008-01, T0008-02, T0008-03, T0008-04, T0008-05, T0008-06 |

## Scope

Implement and execute the full P0 verification specification `AR-P0-01` through `AR-P0-12`, including the revocation-propagation pass/fail rule (no successful protected operation uses a superseded bundle beyond the current-revision-evidence window).

## Acceptance criteria

- [ ] Every row `AR-P0-01`–`AR-P0-12` executed with 100 deterministic repetitions per required topology/packaging plus seeded faults.
- [ ] `AR-P0-08`/`AR-P0-09` specifically cover the joint replay-after-revocation rule from T0008-06.
- [ ] Results recorded in ADR 0008's (and jointly ADR 0007's applicable rows in) evidence ledger.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Authorization and replay §11](../../decisions/0008-0007-authorization-replay-decision-package.md). |
