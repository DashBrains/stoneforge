# T0003-06 — Current-term read-readiness gate

| Field | Value |
| --- | --- |
| ADR | [0003 — Raft library selection](../../adr/0003-raft-library-selection.md) |
| Decision package | — (ADR 0003 evaluation gate; consumed by ADR 0005) |
| Bundle | Foundational |
| Type | Build |
| Status | Not Started |
| Depends on | T0003-02 |

## Scope

Implement the rule that a newly elected leader is not read-ready until it has committed an entry in its current term (normally a no-op) or the library demonstrates an equivalent safe-read proof. Before that point, defer or return `RETRY_LATER` rather than serving a ReadIndex-based linearizable read.

## Acceptance criteria

- [ ] A leader cannot serve a `LINEARIZABLE` read (via T0005-02) until this gate reports ready.
- [ ] A test requests a linearizable read immediately after election, before any current-term entry commits, and observes `RETRY_LATER`/defer rather than a possibly-stale result.
- [ ] Leadership churn while the no-op is uncommitted is exercised and does not violate the gate.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from the T1 finding threaded into `03` and ADR 0005. |
