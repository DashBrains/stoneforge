# T0015-02 — Genesis formation

| Field | Value |
| --- | --- |
| ADR | [0015 — Bootstrap discovery and authentication](../../adr/0015-bootstrap-discovery-and-authentication.md) |
| Decision package | [Bootstrap authority](../../decisions/0015-bootstrap-authority-decision-package.md) §8 "Formation, enrollment, rotation, and recovery" |
| Bundle | A1 |
| Type | Build |
| Status | Not Started |
| Depends on | T0015-01, T0002-04 |

## Scope

Implement first-cluster formation: each initial voter authenticates via mTLS chained to the cluster CA and proves possession of the genesis token; the first node observing a quorum-worth of matching proofs commits the initial metadata configuration, consuming the token atomically at that commit so it can never authorize a second formation.

## Acceptance criteria

- [ ] Genesis token is consumed (durably invalidated in committed metadata) exactly at initial-configuration commit, not before.
- [ ] A duplicate or replayed genesis-token presentation after commit produces no second formation.
- [ ] Partial initial-voter start (some but not all voters present) does not commit a configuration.
- [ ] Wired to T0002-04's system-range bootstrap descriptor.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Bootstrap authority §8](../../decisions/0015-bootstrap-authority-decision-package.md). |
