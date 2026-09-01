# T0004-04 — Snapshot manifest and staged install

| Field | Value |
| --- | --- |
| ADR | [0004 — RocksDB layout and durability](../../adr/0004-rocksdb-layout-and-durability.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Not Started |
| Depends on | T0004-02 |

## Scope

Implement self-describing snapshot manifests (range, descriptor generation, routing epoch, applied index/term, data-format version, checksums) and crash-safe staged installation: stage in a separate directory, verify, then atomically mark active — never copy files over a live RocksDB directory.

## Acceptance criteria

- [ ] Snapshot manifest carries every field ADR 0004 requires and is fsynced before advertisement.
- [ ] Installation stages, verifies, then atomically activates; a crash mid-install leaves the prior state serving, not a partial snapshot.
- [ ] A snapshot from a mismatched range/bounds/configuration is rejected.
- [ ] The only valid local snapshot/log prefix is never deleted until the successor manifest and install marker exist.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0004 and [storage and recovery](../../architecture/05-storage-and-recovery.md)'s snapshot rules. |
