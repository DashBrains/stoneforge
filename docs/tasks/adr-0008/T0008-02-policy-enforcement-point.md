# T0008-02 — Policy-enforcement point (PEP)

| Field | Value |
| --- | --- |
| ADR | [0008 — Authorization resource boundaries](../../adr/0008-authorization-resource-boundaries.md) |
| Decision package | [Authorization and replay](../../decisions/0008-0007-authorization-replay-decision-package.md) §8 |
| Bundle | A2 |
| Type | Build |
| Status | Not Started |
| Depends on | T0008-01 |

## Scope

Implement the per-range policy-enforcement point: point operations require the complete `(namespace, key)` grant; batch requires every operation/key with no partial authorization; scan requires the whole requested span be contained by one grant.

## Acceptance criteria

- [ ] A batch/scan cannot use routing/range boundaries to bypass a policy boundary — matches ADR 0008's required invariant.
- [ ] A split or move does not change what a client's grant authorizes for the same logical keys (uses T0002-03's fencing, not range identity).
- [ ] Peer `Exchange`/snapshot authorization stays on the existing assignment/lease path, never this PEP.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Authorization and replay §8](../../decisions/0008-0007-authorization-replay-decision-package.md). |
