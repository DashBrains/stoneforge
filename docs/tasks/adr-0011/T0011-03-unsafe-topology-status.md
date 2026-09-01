# T0011-03 — `UnsafeTopology` status surface

| Field | Value |
| --- | --- |
| ADR | [0011 — Production topology profiles](../../adr/0011-production-topology-profiles.md) |
| Decision package | [Production topology](../../decisions/0011-production-topology-decision-package.md) §9, §12 step 3 |
| Bundle | C1 |
| Type | Build |
| Status | Not Started |
| Depends on | T0011-02 |

## Scope

Implement the explicit `UnsafeTopology` warning across placement, readiness, bootstrap, repair, and drain paths for single-node/co-located/lower-domain deployments — never reported as a healthy production quorum.

## Acceptance criteria

- [ ] A co-located or single-domain deployment surfaces `UnsafeTopology` in status/readiness output, not just documentation.
- [ ] No automated workflow (bootstrap, repair, drain) treats an `UnsafeTopology` deployment as production-ready.
- [ ] Covered by `TOP-02`.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Production topology §9](../../decisions/0011-production-topology-decision-package.md) and [topology and placement](../../architecture/08-topology-and-placement.md). |
