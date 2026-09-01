# T0008-03 — Policy propagation + current-revision evidence

| Field | Value |
| --- | --- |
| ADR | [0008 — Authorization resource boundaries](../../adr/0008-authorization-resource-boundaries.md) |
| Decision package | [Authorization and replay](../../decisions/0008-0007-authorization-replay-decision-package.md) §8 |
| Bundle | A2 |
| Type | Build |
| Status | Not Started |
| Depends on | T0008-01 |

## Scope

Implement bounded policy-bundle push/fetch and the quorum-confirmed current-revision-evidence mechanism: a PEP may use a bundle only while holding evidence, from a metadata-quorum read, that the bundle revision was current — expiring that evidence after a candidate bounded local window (proposed 5 seconds, pending measurement) rather than comparing clocks across nodes.

## Acceptance criteria

- [ ] A PEP fails closed (rejects mutation, degrades non-mutating calls per the accepted error path) when it cannot refresh current-revision evidence within the window.
- [ ] No protected operation succeeds using a superseded bundle beyond the bound, verified under leader change/partition/restart.
- [ ] The exact window value is recorded as a candidate pending measurement, not asserted as final — matches the decision package's own caveat.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Authorization and replay §8](../../decisions/0008-0007-authorization-replay-decision-package.md). |
