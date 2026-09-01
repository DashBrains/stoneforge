# T0011-02 — Fail-closed placement admission

| Field | Value |
| --- | --- |
| ADR | [0011 — Production topology profiles](../../adr/0011-production-topology-profiles.md) |
| Decision package | [Production topology](../../decisions/0011-production-topology-decision-package.md) §8, §12 step 3 |
| Bundle | C1 |
| Type | Build |
| Status | Not Started |
| Depends on | T0011-01 |

## Scope

Enforce the sole supported production profile: RF=3 data and metadata voters across three distinct, verified zones, one voter per zone. When zones are unavailable, the range stays visibly under-replicated rather than co-locating voters. No rack/host/lower-domain production profile is authorized.

## Acceptance criteria

- [ ] Placement never places two voters of one range in the same zone.
- [ ] With fewer than three eligible zones, placement leaves the range under-replicated rather than relaxing the rule.
- [ ] Metadata voters additionally never bootstrap on shared storage.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Production topology §8](../../decisions/0011-production-topology-decision-package.md). |
