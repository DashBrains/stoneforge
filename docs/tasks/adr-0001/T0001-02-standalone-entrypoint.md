# T0001-02 — Standalone node entrypoint

| Field | Value |
| --- | --- |
| ADR | [0001 — Module and deployment boundaries](../../adr/0001-module-and-deployment-boundaries.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Not Started |
| Depends on | T0001-01 |

## Scope

Build the standalone-process entrypoint that hosts the client API, administration plane, router, internal transport, and range replicas in one executable, per ADR 0001's "a production node may initially host... in one executable." Includes config loading and graceful shutdown; no distributed behavior yet (that arrives with later tasks).

## Acceptance criteria

- [ ] A single process starts, wires the seven modules together per T0001-01's boundaries, and shuts down cleanly on signal.
- [ ] Configuration is loaded from an explicit source (file/env), not hardcoded.
- [ ] Opening the same data directory from two instances is rejected, per ADR 0001/ADR 0011 (deployment models).
- [ ] Startup/shutdown behavior is covered by a process-level test.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0001 and [deployment models](../../architecture/11-deployment-models.md). |
