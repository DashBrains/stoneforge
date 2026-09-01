# T0012-03 — Removed-replica fencing

| Field | Value |
| --- | --- |
| ADR | [0012 — Reconfiguration publication and fencing](../../adr/0012-reconfiguration-publication-and-fencing.md) |
| Decision package | [Transition and routing epochs](../../decisions/0012-0009-transition-epoch-decision-package.md) §8.2, invariant 3 |
| Bundle | B1 |
| Type | Build |
| Status | Not Started |
| Depends on | T0012-02 |

## Scope

Implement local durable fencing for a removed replica: after `ConfigFinal` commit, the removed replica is absent from selectable replicas and locally fenced, so a stale client cannot successfully use an old descriptor to reach it.

## Acceptance criteria

- [ ] A removed replica rejects service/forwarding after finalization even if it later reconnects with old disk state.
- [ ] Cleanup (file deletion) requires the durable fence confirmation plus a descriptor/config mismatch check — never reintroduces routing authority.
- [ ] Covered by `P0-TR-04`.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Transition and routing epochs §8.2](../../decisions/0012-0009-transition-epoch-decision-package.md). |
