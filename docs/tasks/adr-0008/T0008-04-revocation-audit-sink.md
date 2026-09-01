# T0008-04 — Revocation flow + audit sink

| Field | Value |
| --- | --- |
| ADR | [0008 — Authorization resource boundaries](../../adr/0008-authorization-resource-boundaries.md) |
| Decision package | [Authorization and replay](../../decisions/0008-0007-authorization-replay-decision-package.md) §8 |
| Bundle | A2 |
| Type | Build |
| Status | Not Started |
| Depends on | T0008-03 |

## Scope

Implement emergency revocation (publish a higher policy revision immediately) and the redacted audit sink recording principal, action, logical resource, routed range, policy decision/version, request ID, and outcome without values or credentials.

## Acceptance criteria

- [ ] Revocation propagates via the same current-revision-evidence mechanism as ordinary policy updates — no separate revocation channel.
- [ ] Audit records never contain values, bearer material, or full credentials.
- [ ] Every allow/deny/replay-denial decision is audited.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Authorization and replay §8](../../decisions/0008-0007-authorization-replay-decision-package.md). |
