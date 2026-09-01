# T0001-03 — Embedded local-mode API

| Field | Value |
| --- | --- |
| ADR | [0001 — Module and deployment boundaries](../../adr/0001-module-and-deployment-boundaries.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Not Started |
| Depends on | T0001-01 |

## Scope

Build the in-process embedded-local API: a single-node engine with no networking, no quorum availability, and an exclusive data-directory lock, per ADR 0001 and [deployment models](../../architecture/11-deployment-models.md). This is explicitly the "no distributed guarantees" profile.

## Acceptance criteria

- [ ] An embedding host can start/stop a local engine in-process with no listener bound.
- [ ] The data directory is exclusively locked; opening it twice is rejected.
- [ ] The engine surfaces that it has no quorum/availability guarantee (status/API signal, not just documentation).
- [ ] `close()` drains admission to a documented boundary and reports whether shutdown completed cleanly, per ADR 0001.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0001 and [deployment models](../../architecture/11-deployment-models.md). |
