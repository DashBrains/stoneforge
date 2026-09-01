# T0012-01 — `ReconfigurationIntent` record

| Field | Value |
| --- | --- |
| ADR | [0012 — Reconfiguration publication and fencing](../../adr/0012-reconfiguration-publication-and-fencing.md) |
| Decision package | [Transition and routing epochs](../../decisions/0012-0009-transition-epoch-decision-package.md) §8.1 |
| Bundle | B1 |
| Type | Build |
| Status | Not Started |
| Depends on | T0002-03, T0015-03 |

## Scope

Implement the durable `ReconfigurationIntent` orchestration record keyed by `(range_id, transition_id)`, storing target configuration, phase, expected prior `raft_configuration_id`, and observed committed configuration identity. It is orchestration only — the range Raft log remains authoritative for `ConfigJoint`/`ConfigFinal`.

## Acceptance criteria

- [ ] A conditional metadata mutation advances an intent only when its expected prior configuration matches the reported committed range configuration.
- [ ] A reconciler reads committed range state after every retry/leader-change/restart/unknown-response, per §8.1.
- [ ] Metadata intent never emits a new Raft configuration entry merely to appear current.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Transition and routing epochs §8.1](../../decisions/0012-0009-transition-epoch-decision-package.md). |
