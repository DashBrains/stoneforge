# T0002-01 — Byte-key ordering and comparator

| Field | Value |
| --- | --- |
| ADR | [0002 — Range sharding and descriptor epochs](../../adr/0002-range-sharding-and-descriptor-epochs.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Done |
| Depends on | T0001-01 |

## Scope

Implement the canonical unsigned lexicographic byte-key comparator and the namespace-prefixed internal key codec described in [key model and consistency](../../architecture/01-key-model-and-consistency.md), matching RocksDB's built-in bytewise comparator exactly. This is the ordering every other range/storage task depends on.

## Implementation notes

Both live in `storage-engine` (`com.dashbrains.stoneforge.storage`), the module ADR 0001 assigns RocksDB-facing concerns to:

- **`UnsignedLexicographicByteArrayComparator`**: compares the first differing byte unsigned (`0..255`), shorter-is-prefix sorts first. Used only for in-JVM ordering — never installed into RocksDB's `Options`, since the architecture explicitly prohibits a custom comparator. There is no code path anywhere in this module that calls `Options.setComparator(...)`; the prohibition is structural (nothing to opt out of), not a runtime check.
- **`ByteKey`**: wraps a defensively-copied `ByteArray` (copied on both construction and `toByteArray()` export, so mutating either side afterward cannot change the key's identity) with correct structural `equals`/`hashCode` — a raw `ByteArray` compares by reference, which would silently break every later type that needs value equality on a key (round-trip tests, descriptor equality, etc.). Orders via `Comparable<ByteKey>` using the comparator above.
- **`InternalKeyCodec`**: encodes `(namespace, key)` as a fixed 4-byte big-endian namespace-length prefix, then the namespace bytes, then the key bytes. Provably collision-proof (two distinct pairs can never encode identically — proven in the KDoc and by a dedicated test using the classic ambiguous-concatenation case: `"ab"+"c"` vs `"a"+"bc"`). Preserves within-namespace key order (a shared namespace prefix never affects suffix ordering) and keeps different namespaces from interleaving (they sort by declared length first).

`ByteKeyOrderingTest` covers the three worked examples from the key-model document, `ByteKey`'s defensive-copy and structural-equality behavior, and the acceptance-critical property test: 500 randomly generated distinct keys are written into a **real RocksDB instance** (`org.rocksdb:rocksdbjni:10.2.1`, already used by this repo's root benchmark) with its default comparator, read back via iterator, and the observed order is asserted identical to sorting the same keys with `UnsignedLexicographicByteArrayComparator` — this proves the comparator matches RocksDB's actual behavior, not just a re-implementation of our own understanding of it. `InternalKeyCodecTest` covers round-trip (including empty namespace/key), the collision-proof case, within-namespace ordering plus cross-namespace non-interleaving, and rejection of a too-short internal key.

Verified via `./gradlew :storage-engine:test` (9/9 passing — 4 `ByteKeyOrderingTest`, 5 `InternalKeyCodecTest` — confirmed in the JUnit XML report).

## Acceptance criteria

- [x] Comparator implements unsigned (0..255) byte-wise comparison with prefix-shorter-sorts-first, matching the worked examples in the key-model document.
- [x] Internal key encoding begins with a namespace discriminator; namespace isolation is preserved under comparison.
- [x] A property test confirms the comparator's ordering is identical to RocksDB's default bytewise comparator across generated key sets.
- [x] Installing a custom RocksDB comparator is explicitly prohibited in code/config (matches the architecture's stated prohibition).

## Independent audit verdict

**Verdict: accepted — `Done`.** Commit `fdfc0c4` is on `main`. The comparator implements unsigned lexicographic ordering with prefix-shorter-first semantics; `ByteKey` preserves immutable value identity; the namespace-length codec is collision-free and preserves ordering within a namespace; and the tests compare 500 generated keys against a real RocksDB instance using its default comparator. No production code installs a custom RocksDB comparator. All task acceptance criteria are satisfied. The RocksDB test leaves its temporary directory for process cleanup, which is minor test hygiene and not a correctness or scope blocker; ADR 0004's storage-opening task must continue to preserve the no-custom-comparator rule.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [key model and consistency](../../architecture/01-key-model-and-consistency.md). |
| 2026-09-03 | implementer | Implemented | `ByteKey`, `UnsignedLexicographicByteArrayComparator`, and `InternalKeyCodec` added to `storage-engine`, with a RocksDB-backed property test (9/9 passing). `./gradlew :storage-engine:test` passes locally. Not yet independently audited. |
| 2026-09-03 | independent auditor | Audited | **Accepted.** Reviewed `fdfc0c4`, comparator/key/codec source, ADR 0002 and the key-model contract, plus the RocksDB-backed and codec tests. All four acceptance criteria are implemented; temporary-directory cleanup is a non-blocking test-hygiene note. |
| 2026-09-03 | integration branch | Done | Independent audit passed and `fdfc0c4` is committed on `main`. |
