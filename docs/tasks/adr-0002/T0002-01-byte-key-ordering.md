# T0002-01 — Byte-key ordering and comparator

| Field | Value |
| --- | --- |
| ADR | [0002 — Range sharding and descriptor epochs](../../adr/0002-range-sharding-and-descriptor-epochs.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Not Started |
| Depends on | T0001-01 |

## Scope

Implement the canonical unsigned lexicographic byte-key comparator and the namespace-prefixed internal key codec described in [key model and consistency](../../architecture/01-key-model-and-consistency.md), matching RocksDB's built-in bytewise comparator exactly. This is the ordering every other range/storage task depends on.

## Acceptance criteria

- [ ] Comparator implements unsigned (0..255) byte-wise comparison with prefix-shorter-sorts-first, matching the worked examples in the key-model document.
- [ ] Internal key encoding begins with a namespace discriminator; namespace isolation is preserved under comparison.
- [ ] A property test confirms the comparator's ordering is identical to RocksDB's default bytewise comparator across generated key sets.
- [ ] Installing a custom RocksDB comparator is explicitly prohibited in code/config (matches the architecture's stated prohibition).

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [key model and consistency](../../architecture/01-key-model-and-consistency.md). |
