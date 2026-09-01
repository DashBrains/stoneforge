# T0001-04 — Embedded distributed-node hosting contract

| Field | Value |
| --- | --- |
| ADR | [0001 — Module and deployment boundaries](../../adr/0001-module-and-deployment-boundaries.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Not Started |
| Depends on | T0001-01 |

## Scope

Define and implement the lifecycle-ownership contract an embedding host must fulfill to run a full distributed node in-process: stable node/cluster identity, exclusive data-directory lock, executor/thread budgets, network listeners, credential/certificate rotation callbacks, metrics/logs/tracing hooks, and graceful shutdown deadlines, per ADR 0001 and [deployment models](../../architecture/11-deployment-models.md).

## Acceptance criteria

- [ ] A host application can supply/accept ownership of every item ADR 0001 lists under "Lifecycle ownership" through an explicit API, not an implicit default.
- [ ] Missing a mandatory safety reserve (resource budget) is rejected at configuration time, not silently accepted.
- [ ] Host thread starvation or a blocked callback is observable as degraded health, not silent election storms.
- [ ] Embedded and standalone profiles are exercised against the same engine behavior in a shared test.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0001 and [deployment models](../../architecture/11-deployment-models.md). |
