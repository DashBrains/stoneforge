# T0008-05 — Admin policy/issuer/audit scopes

| Field | Value |
| --- | --- |
| ADR | [0008 — Authorization resource boundaries](../../adr/0008-authorization-resource-boundaries.md) |
| Decision package | [Authorization and replay](../../decisions/0008-0007-authorization-replay-decision-package.md) §9 |
| Bundle | A2 |
| Type | Build |
| Status | Not Started |
| Depends on | T0008-01 |

## Scope

Implement `UpdatePolicy`, `GetPolicyStatus`, and issuer/key-rotation admin operations from `admin-v1.proto`, each with its own separately scoped authorization — no client grant authorizes admin work, and no admin credential is implied by policy authorship alone.

## Acceptance criteria

- [ ] Each admin method has a distinct authorization scope, tested independently.
- [ ] A client credential invoking an admin method fails regardless of its data-plane grants.
- [ ] Privileged incident-audit correlation queries (for replay-denial investigation) are separately authorized and audited.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Authorization and replay §9](../../decisions/0008-0007-authorization-replay-decision-package.md) and `admin-v1.proto`. |
