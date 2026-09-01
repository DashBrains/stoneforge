# T0011-04 — Placement explanation + observability

| Field | Value |
| --- | --- |
| ADR | [0011 — Production topology profiles](../../adr/0011-production-topology-profiles.md) |
| Decision package | [Production topology](../../decisions/0011-production-topology-decision-package.md) §9 |
| Bundle | C1 |
| Type | Build |
| Status | Not Started |
| Depends on | T0011-02 |

## Scope

Expose selected/excluded placement candidates, constraints, and current capacity observations in status output, per [topology and placement](../../architecture/08-topology-and-placement.md)'s operator-visibility requirement.

## Acceptance criteria

- [ ] Every placement decision (or refusal) records a human-readable explanation retrievable via status/admin API.
- [ ] Unknown or stale capacity observations are shown as unknown, never fabricated as safe.
- [ ] Covered by `TOP-03` and `TOP-04`.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Production topology §9](../../decisions/0011-production-topology-decision-package.md). |
