# T0008-01 — Policy/credential schema

| Field | Value |
| --- | --- |
| ADR | [0008 — Authorization resource boundaries](../../adr/0008-authorization-resource-boundaries.md) |
| Decision package | [Authorization and replay](../../decisions/0008-0007-authorization-replay-decision-package.md) §8 "Selected direction" |
| Bundle | A2 |
| Type | Build |
| Status | Not Started |
| Depends on | T0015-04 |

## Scope

Define canonical identity claims (issuer, subject, cluster_id, credential key ID, credential epoch), the namespace/action/span policy grammar, and the versioned policy-bundle digest/revision scheme, per the decision package's §8.

## Acceptance criteria

- [ ] Credential issuer is the project's own cluster CA/issuer by default; an external issuer is an optional integration point, not a requirement (per the Gate-A review's open-source correction).
- [ ] Policy grants a canonical subject actions over a namespace plus a half-open key span or explicit prefix, using T0002-01's byte-ordering rules.
- [ ] Each policy update commits a monotonic `policy_revision` with a bundle digest.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Authorization and replay §8](../../decisions/0008-0007-authorization-replay-decision-package.md). |
