# T0015-01 — Cluster init / join-token CLI

| Field | Value |
| --- | --- |
| ADR | [0015 — Bootstrap discovery and authentication](../../adr/0015-bootstrap-discovery-and-authentication.md) |
| Decision package | [Bootstrap authority](../../decisions/0015-bootstrap-authority-decision-package.md) §8, §12 step 1 |
| Bundle | A1 |
| Type | Build |
| Status | Not Started |
| Depends on | T0001-02 |

## Scope

Implement the operator-facing tooling that generates (or accepts) a cluster CA, cluster ID, and one-time high-entropy genesis token (`cluster init`), and issues single-use enrollment tokens against a running quorum (`node join-token create`), per the decision package's §8 selected design.

## Acceptance criteria

- [ ] `cluster init`-equivalent produces a cluster CA bundle, cluster ID, and genesis token without ever logging secret material.
- [ ] `join-token create`-equivalent is an authenticated admin operation against a running quorum, per ADR 0016/0008 admin-scope rules.
- [ ] No signed-manifest or DNS-based bootstrap path exists; matches the decision package's rejection of alternative B.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Bootstrap authority §8](../../decisions/0015-bootstrap-authority-decision-package.md). |
