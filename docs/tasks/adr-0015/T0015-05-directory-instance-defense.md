# T0015-05 — Directory-instance / copied-identity defense

| Field | Value |
| --- | --- |
| ADR | [0015 — Bootstrap discovery and authentication](../../adr/0015-bootstrap-discovery-and-authentication.md) |
| Decision package | [Bootstrap authority](../../decisions/0015-bootstrap-authority-decision-package.md) §8 "Directory and copied-identity defense" |
| Bundle | A1 |
| Type | Build |
| Status | Not Started |
| Depends on | T0015-02 |

## Scope

Implement a durable directory-instance ID generated on fresh initialization, sealed in the data directory, and bound to the node's public key in committed metadata. Startup rejects a mismatch, a duplicate active binding, or a data directory already bound to another node/cluster/restore epoch.

## Acceptance criteria

- [ ] A copied data directory presented under a different node identity fails startup.
- [ ] A duplicate active binding for one directory-instance ID is rejected.
- [ ] Covered by `BA-P0-04`.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Bootstrap authority §8](../../decisions/0015-bootstrap-authority-decision-package.md). |
