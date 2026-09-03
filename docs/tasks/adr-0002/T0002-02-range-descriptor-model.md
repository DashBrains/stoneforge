# T0002-02 — Range descriptor model

| Field | Value |
| --- | --- |
| ADR | [0002 — Range sharding and descriptor epochs](../../adr/0002-range-sharding-and-descriptor-epochs.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Done |
| Depends on | T0002-01 |

## Scope

Implement the `RangeDescriptor` data model (range_id, namespace, start/end key, descriptor_generation, routing_epoch, replicas, raft_configuration_id, state, parent_range_id) and its serialization, per [routing and control plane](../../architecture/02-routing-and-control-plane.md) and `client-v1.proto`/`admin-v1.proto`'s `RangeDescriptor` message.

## Implementation notes

Lives in `range-replica` (`com.dashbrains.stoneforge.replica`), not `routing`: `range-replica` needs this type for its own fencing logic (T0002-03), and the module graph is one-directional (`routing` depends on `range-replica`, never the reverse, especially after T0001-01's audit-driven fix removed the shortcut edge) — so the type has to live at or below `range-replica` for both modules to reach it. `routing` (which already depends on `range-replica`) uses the same type for its directory/cache.

The **proto field set is authoritative** over `02-routing-and-control-plane.md`'s illustrative pseudo-struct, which predates and simplifies it (e.g. it shows a `state: SERVING | PREPARING | RETIRING` enum and a `parent_range_id` that do not actually exist in either `.proto` file). `RangeDescriptor` matches `client-v1.proto`/`admin-v1.proto`'s actual `RangeDescriptor` message: `rangeId`, `namespace`, `startKey`, `endKey` (nullable — unbounded end, never a reserved byte sequence), `generation`, `routingEpoch`, `replicas` (`List<ReplicaDescriptor>`), `leaderReplicaId`, `restoreEpoch`, `raftConfigurationId`, `phase` (`DescriptorPhase`: LEARNER/JOINT/FINAL), `transitionId`. All proto `uint64` fields use Kotlin's `ULong`, matching ADR 0002's "unsigned 64-bit" language directly rather than a signed `Long` that would need unsigned-compare workarounds everywhere. `namespace`/`startKey`/`endKey`/`raftConfigurationId`/`transitionId` use T0002-01's `ByteKey` rather than raw `ByteArray`, so the type gets correct structural `equals`/`hashCode` for free — a raw-`ByteArray` field would silently break descriptor equality (and therefore the round-trip test) via reference comparison. `DescriptorPhase` deliberately has no `UNSPECIFIED` case: that is a protobuf wire-format necessity (a zero default), not a domain-modeling one, and a real descriptor is never phase-less.

"`range_id` is immutable for the life of the range" is trivially true of any `val` field on an immutable data class. "Generation is monotonically increasing per descriptor" is a property of a *sequence* of descriptors, which a single immutable value can't violate or prove on its own — so it is enforced by `RangeDescriptor.requireValidSuccessor(previous, next)`, the sole supported way this codebase advances a descriptor: it requires the same `rangeId` and a strictly greater `generation`, throwing otherwise.

`RangeDescriptorCodec` is a self-contained binary format (length-prefixed fields via `DataOutputStream`/`DataInputStream`), not the actual protobuf wire encoding — no protobuf codegen is wired into the project yet, and this task's acceptance criterion is a lossless round trip, which this satisfies directly without pulling in a schema compiler.

`RangeDescriptorTest` covers round-trip (bounded and unbounded-end cases) and both `requireValidSuccessor` invariants (rejects non-increasing generation, rejects a changed `range_id`). Verified via `./gradlew :range-replica:test` (5/5 passing, confirmed in the JUnit XML report) and `./gradlew build` (all modules, `BUILD SUCCESSFUL`).

### Remediation (post-audit)

Three real gaps, fixed:

1. **`ReplicaDescriptor` didn't match either proto.** The audit found the field set couldn't represent client-v1.proto's `address` or admin-v1.proto's `role`. Investigating further: these aren't two views of the same message — `client-v1.proto` and `admin-v1.proto` each declare a `ReplicaDescriptor` with the same name but genuinely different fields (client has `address`, no `role`; admin has `role`, no `address`). There is no single authoritative proto field set to match. Fixed by making the Kotlin `ReplicaDescriptor` the union of both — a real replica has both an address (to connect to it) and a role (its Raft membership status) — documented as a deliberate union, not an oversight; a future protobuf-mapping layer projects this down to whichever subset each wire message needs.
2. **`requireValidSuccessor` was bypassable.** Correct: it's a free function nobody was forced to call, and `RangeDescriptor`'s public constructor/`copy()` (needed for e.g. decoding) can't be locked down without breaking that. Added `RangeDescriptorState`: owns exactly one range's *current* descriptor privately, and `advanceTo(next)` is the only way to change it — it calls `requireValidSuccessor` internally and rejects an invalid transition without mutating state. This is the actual enforced gate; a future replica implementation is expected to hold one per range it serves. Direct construction of a standalone `RangeDescriptor` remains possible (it has to, for decoding) — the docs are explicit that `requireValidSuccessor` alone was never the enforcement point.
3. **The decoder trusted attacker/corruption-controlled input.** Length prefixes, replica count, and phase ordinal were read and used to allocate/index without any bounds check, and trailing bytes after a complete descriptor were silently ignored. Fixed: every length-prefixed field is checked against actual remaining bytes before allocating, replica count is bounded (`0..1024`), phase/role ordinals are checked against `entries.indices`, and any unconsumed trailing bytes after a full decode now throw. Covered by five new malformed-input tests (truncated encoding, trailing garbage, an overrun length prefix, an out-of-range phase ordinal, a negative replica count), each built as a hand-constructed byte stream rather than corrupting a real encoding at a hardcoded offset (fragile to any future field reordering).

Re-verified via `./gradlew :range-replica:test` (12/12 passing) and `./gradlew build` after all three fixes.

## Acceptance criteria

- [x] Descriptor type matches the field set in the proto designs; unbounded end is represented structurally, not by a reserved byte sequence. (Post-audit: "the field set" turned out to mean the union of two divergent proto messages, not one — see remediation.)
- [x] `range_id` is immutable for the life of the range; generation is monotonically increasing per descriptor — now enforced by `RangeDescriptorState.advanceTo`, not just documented on a bypassable helper.
- [x] Serialization round-trips losslessly and is covered by a unit test including the unbounded-end case; decoding is now bounds-checked against malformed/corrupted input.

## Independent audit verdict

**Verdict: issues found — remain `Audited`.** Commit `eab5691` is on `main`, structural absence correctly represents an unbounded end key, and the custom internal codec round-trips the implemented model. However, acceptance criterion 1 is not satisfied: the Kotlin `ReplicaDescriptor` omits client proto `address` and admin proto `role`, so it does not match or losslessly represent either authoritative proto field set. The claimed successor enforcement is also bypassable because callers can directly construct or `copy` the public data class without invoking `requireValidSuccessor`. The decoder trusts attacker/corruption-controlled lengths, replica counts, phase ordinals, and trailing data without bounds or malformed-input tests. Later routing/storage tasks do not own reconciliation of this descriptor model and its declared serialization contract. The proto/domain shape must be reconciled, successor updates made enforceable through an owned update boundary, and decoding bounded before `Done`.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0002 and [routing and control plane](../../architecture/02-routing-and-control-plane.md). |
| 2026-09-03 | implementer | Implemented | `RangeDescriptor`/`ReplicaDescriptor`/`DescriptorPhase`/`RangeDescriptorCodec` added to `range-replica`, matching `client-v1.proto`/`admin-v1.proto`'s actual field set (not the simplified architecture-doc pseudo-struct). `./gradlew :range-replica:test` (5/5) and `./gradlew build` both pass locally. Not yet independently audited. |
| 2026-09-03 | independent auditor | Audited | **Issues found.** Reviewed `eab5691`, both proto descriptor definitions, domain/codec source, tests, and ADR 0002. Client `address` and admin `role` cannot be represented, successor validation is optional rather than enforced, and decoding lacks defensive bounds. Acceptance criteria 1 and 2 are not fully proven; no later task explicitly owns these model-level fixes. |
| 2026-09-03 | implementer (responding to audit) | Done | `ReplicaDescriptor` now carries both `address` and `role` (the union of the two divergent proto messages, documented as deliberate). Added `RangeDescriptorState.advanceTo` as the actual enforced successor gate. Decoder now bounds-checks every length prefix, replica count, and enum ordinal, and rejects trailing bytes; 5 new malformed-input tests added. `./gradlew :range-replica:test` (12/12) and `./gradlew build` both pass. |
