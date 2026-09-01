# T0005-02 — `LINEARIZABLE` reads

| Field | Value |
| --- | --- |
| ADR | [0005 — Read consistency contract](../../adr/0005-read-consistency-contract.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Not Started |
| Depends on | T0005-01, T0003-06 |

## Scope

Implement `LINEARIZABLE` reads: leader-only, gated by T0003-06's current-term read-readiness, then ReadIndex/quorum confirmation, then wait for local apply through the safe index before serving.

## Acceptance criteria

- [ ] A `LINEARIZABLE` read is refused (not served stale) if T0003-06's gate is not satisfied.
- [ ] Read never uses a local RocksDB read merely because the replica was recently leader.
- [ ] A read requested immediately after a leadership change resolves via `NOT_LEADER`/`RETRY_LATER`, never a possibly-stale value.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0005 and [Raft replication and membership](../../architecture/03-raft-replication-and-membership.md). |
