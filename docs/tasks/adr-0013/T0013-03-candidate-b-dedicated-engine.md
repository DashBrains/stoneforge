# T0013-03 — Candidate B adapter: dedicated append-only engine

| Field | Value |
| --- | --- |
| ADR | [0013 — Raft log backend and I/O isolation](../../adr/0013-raft-log-backend-and-io-isolation.md) |
| Decision package | [Raft log and I/O isolation](../../decisions/0013-raft-log-io-isolation-decision-package.md) §6, candidate B |
| Bundle | C2 |
| Type | Build |
| Status | Not Started |
| Depends on | T0013-01 |

## Scope

Implement the Raft log on a dedicated append-only engine, isolated from RocksDB state-machine writes, as the second comparison candidate.

## Acceptance criteria

- [ ] Plugs into T0013-01's harness without harness-level special-casing.
- [ ] Defines its own durable-format, recovery, and migration semantics distinctly from RocksDB's, per ADR 0013's requirements.
- [ ] Explicitly labeled a benchmark candidate, not a production commitment.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Raft log and I/O isolation §6](../../decisions/0013-raft-log-io-isolation-decision-package.md). |
