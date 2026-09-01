# T0004-02 — Atomic apply boundary

| Field | Value |
| --- | --- |
| ADR | [0004 — RocksDB layout and durability](../../adr/0004-rocksdb-layout-and-durability.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Not Started |
| Depends on | T0004-01, T0003-01 |

## Scope

Implement the required atomic apply boundary from [storage and recovery](../../architecture/05-storage-and-recovery.md): for a committed Raft entry, one synchronous RocksDB `WriteBatch` containing user puts/deletes, the deterministic conditional/batch result, `applied_index`/`applied_term`, any lifecycle change, and required durable response metadata.

## Acceptance criteria

- [ ] A committed entry's apply is one atomic write; no partial visibility of user state without the matching `applied_index`.
- [ ] Recovery replays only from `applied_index + 1`; it never re-applies an already-applied entry.
- [ ] A crash between "user state written" and "applied_index written" is impossible by construction (single `WriteBatch`), verified by a fault test (feeds T0003-03).
- [ ] This is the write path T0006-01, T0007-01, and T0007-03 build on — no consumer bypasses it.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [storage and recovery](../../architecture/05-storage-and-recovery.md)'s atomic apply boundary. |
