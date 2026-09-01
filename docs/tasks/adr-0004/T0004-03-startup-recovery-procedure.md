# T0004-03 — Startup/recovery procedure

| Field | Value |
| --- | --- |
| ADR | [0004 — RocksDB layout and durability](../../adr/0004-rocksdb-layout-and-durability.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Not Started |
| Depends on | T0004-02 |

## Scope

Implement the six-step startup/recovery procedure from [storage and recovery](../../architecture/05-storage-and-recovery.md): validate format/comparator/checksums, load durable state from one coherent view, validate snapshot/`applied_index` agreement, restore the log suffix, replay committed entries atomically, then join the current configuration before serving.

## Acceptance criteria

- [ ] A node never serves RocksDB contents immediately on start without completing all six steps.
- [ ] Corrupt or missing local state results in quarantine (learner rejoin required), never automatic voter promotion.
- [ ] Gaps, conflicting terms, or corruption in the log suffix are rejected rather than guessed past.
- [ ] Covered by a restart test that exercises at least one failure at each of the six steps.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [storage and recovery](../../architecture/05-storage-and-recovery.md)'s startup procedure. |
