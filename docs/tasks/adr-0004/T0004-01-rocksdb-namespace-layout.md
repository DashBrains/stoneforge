# T0004-01 — RocksDB namespace layout

| Field | Value |
| --- | --- |
| ADR | [0004 — RocksDB layout and durability](../../adr/0004-rocksdb-layout-and-durability.md) |
| Decision package | — (Accepted ADR, no Gate-A package; `raft_log` physical placement reopened by [ADR 0013](../../adr/0013-raft-log-backend-and-io-isolation.md)) |
| Bundle | Foundational |
| Type | Build |
| Status | Not Started |
| Depends on | T0001-01 |

## Scope

Implement the column-family/prefix layout for `data`, `raft_meta`, `range_meta`, `snapshots`, and `local_meta` in one node-local RocksDB database, per ADR 0004. `raft_log` is deliberately left as a logical placeholder — its physical placement is ADR 0013's open decision, not this task's.

## Acceptance criteria

- [ ] Each namespace is logically isolated (column family or collision-proof prefix) and user requests cannot address an internal namespace.
- [ ] Physical key encoding begins with a namespace discriminator and uses order-preserving components where scans require it (uses T0002-01's comparator).
- [ ] No RocksDB comparator other than the built-in bytewise comparator is configured.
- [ ] `raft_log` is represented as a logical area only; no physical backend decision is embedded in this task.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0004's namespace table. |
