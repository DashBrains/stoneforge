# T0012-04 — Reconciliation on crash/leader-change

| Field | Value |
| --- | --- |
| ADR | [0012 — Reconfiguration publication and fencing](../../adr/0012-reconfiguration-publication-and-fencing.md) |
| Decision package | [Transition and routing epochs](../../decisions/0012-0009-transition-epoch-decision-package.md) §8.1, invariant 4 |
| Bundle | B1 |
| Type | Build |
| Status | Not Started |
| Depends on | T0012-02 |

## Scope

Implement the reconciler that runs after every retry, metadata-leader change, range-leader change, and restart: read the range's committed configuration and either advance the same intent, mark it complete, or report a conflict — never replaying an unrelated configuration change.

## Acceptance criteria

- [ ] Reconciliation converges metadata intent to committed range state without appending a new, unrelated Raft configuration entry.
- [ ] At most one unfinalized voter-set transition exists per range at any time (ADR 0012 invariant 5).
- [ ] Covered by `P0-TR-05` and `P0-TR-06`.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Transition and routing epochs §8.1](../../decisions/0012-0009-transition-epoch-decision-package.md). |
