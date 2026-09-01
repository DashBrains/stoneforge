# T0012-02 — Descriptor phase mapping

| Field | Value |
| --- | --- |
| ADR | [0012 — Reconfiguration publication and fencing](../../adr/0012-reconfiguration-publication-and-fencing.md) |
| Decision package | [Transition and routing epochs](../../decisions/0012-0009-transition-epoch-decision-package.md) §8.2 |
| Bundle | B1 |
| Type | Build |
| Status | Not Started |
| Depends on | T0012-01, T0003-04 |

## Scope

Implement the exact phase-to-descriptor mapping table from the decision package: learner-assigned (non-serving), `ConfigJoint` committed (joint view, `raft_configuration_id` = that exact committed configuration), `ConfigFinal` committed (final view, removed replicas absent/fenced), and cleanup (no routing authority reintroduced).

## Acceptance criteria

- [ ] A matching client generation during the joint phase proves only that exact committed joint configuration and role set — never asserted as final membership.
- [ ] `raft_configuration_id` is wired to committed Raft configuration identity, not a metadata-side guess.
- [ ] Descriptor/generation/epoch advance exactly at the commits the mapping table specifies — no extra or missing bump.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Transition and routing epochs §8.2](../../decisions/0012-0009-transition-epoch-decision-package.md); resolves the T3 ambiguity from round 003. |
