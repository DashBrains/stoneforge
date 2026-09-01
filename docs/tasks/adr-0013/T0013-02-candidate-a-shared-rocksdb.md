# T0013-02 — Candidate A adapter: shared RocksDB

| Field | Value |
| --- | --- |
| ADR | [0013 — Raft log backend and I/O isolation](../../adr/0013-raft-log-backend-and-io-isolation.md) |
| Decision package | [Raft log and I/O isolation](../../decisions/0013-raft-log-io-isolation-decision-package.md) §6, candidate A |
| Bundle | C2 |
| Type | Build |
| Status | Not Started |
| Depends on | T0013-01 |

## Scope

Implement the Raft log in the shared node RocksDB database (current logical default from T0004-01) as one comparison candidate, without representing it as the accepted production backend.

## Acceptance criteria

- [ ] Plugs into T0013-01's harness without harness-level special-casing.
- [ ] Preserves the accepted atomic-apply boundary (T0004-02) unmodified.
- [ ] Explicitly labeled a benchmark candidate, not a production commitment, in code comments and docs.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Raft log and I/O isolation §6](../../decisions/0013-raft-log-io-isolation-decision-package.md). |
