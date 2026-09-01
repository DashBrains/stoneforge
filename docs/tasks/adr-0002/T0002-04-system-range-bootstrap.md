# T0002-04 — System-range bootstrap descriptor

| Field | Value |
| --- | --- |
| ADR | [0002 — Range sharding and descriptor epochs](../../adr/0002-range-sharding-and-descriptor-epochs.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Not Started |
| Depends on | T0002-02 |

## Scope

Implement the fixed, reserved system-range descriptor and its static-bootstrap-config-driven initial state, per [control plane](../../architecture/06-control-plane.md)'s "one metadata range per cluster" V1 target. This is the directory's own bootstrap record, distinct from user ranges.

## Acceptance criteria

- [ ] A single system-range descriptor exists per cluster, sourced from static bootstrap configuration rather than discovered.
- [ ] The system range is distinguishable from user ranges in the descriptor model (reserved namespace/ID).
- [ ] Later user-range descriptors are published only through the system range, never independently.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [control plane](../../architecture/06-control-plane.md). |
