# T0002-02 — Range descriptor model

| Field | Value |
| --- | --- |
| ADR | [0002 — Range sharding and descriptor epochs](../../adr/0002-range-sharding-and-descriptor-epochs.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Implemented |
| Depends on | T0002-01 |

## Scope

Implement the `RangeDescriptor` data model (range_id, namespace, start/end key, descriptor_generation, routing_epoch, replicas, raft_configuration_id, state, parent_range_id) and its serialization, per [routing and control plane](../../architecture/02-routing-and-control-plane.md) and `client-v1.proto`/`admin-v1.proto`'s `RangeDescriptor` message.

## Implementation notes

Lives in `range-replica` (`com.dashbrains.stoneforge.replica`), not `routing`: `range-replica` needs this type for its own fencing logic (T0002-03), and the module graph is one-directional (`routing` depends on `range-replica`, never the reverse, especially after T0001-01's audit-driven fix removed the shortcut edge) — so the type has to live at or below `range-replica` for both modules to reach it. `routing` (which already depends on `range-replica`) uses the same type for its directory/cache.

The **proto field set is authoritative** over `02-routing-and-control-plane.md`'s illustrative pseudo-struct, which predates and simplifies it (e.g. it shows a `state: SERVING | PREPARING | RETIRING` enum and a `parent_range_id` that do not actually exist in either `.proto` file). `RangeDescriptor` matches `client-v1.proto`/`admin-v1.proto`'s actual `RangeDescriptor` message: `rangeId`, `namespace`, `startKey`, `endKey` (nullable — unbounded end, never a reserved byte sequence), `generation`, `routingEpoch`, `replicas` (`List<ReplicaDescriptor>`), `leaderReplicaId`, `restoreEpoch`, `raftConfigurationId`, `phase` (`DescriptorPhase`: LEARNER/JOINT/FINAL), `transitionId`. All proto `uint64` fields use Kotlin's `ULong`, matching ADR 0002's "unsigned 64-bit" language directly rather than a signed `Long` that would need unsigned-compare workarounds everywhere. `namespace`/`startKey`/`endKey`/`raftConfigurationId`/`transitionId` use T0002-01's `ByteKey` rather than raw `ByteArray`, so the type gets correct structural `equals`/`hashCode` for free — a raw-`ByteArray` field would silently break descriptor equality (and therefore the round-trip test) via reference comparison. `DescriptorPhase` deliberately has no `UNSPECIFIED` case: that is a protobuf wire-format necessity (a zero default), not a domain-modeling one, and a real descriptor is never phase-less.

"`range_id` is immutable for the life of the range" is trivially true of any `val` field on an immutable data class. "Generation is monotonically increasing per descriptor" is a property of a *sequence* of descriptors, which a single immutable value can't violate or prove on its own — so it is enforced by `RangeDescriptor.requireValidSuccessor(previous, next)`, the sole supported way this codebase advances a descriptor: it requires the same `rangeId` and a strictly greater `generation`, throwing otherwise.

`RangeDescriptorCodec` is a self-contained binary format (length-prefixed fields via `DataOutputStream`/`DataInputStream`), not the actual protobuf wire encoding — no protobuf codegen is wired into the project yet, and this task's acceptance criterion is a lossless round trip, which this satisfies directly without pulling in a schema compiler.

`RangeDescriptorTest` covers round-trip (bounded and unbounded-end cases) and both `requireValidSuccessor` invariants (rejects non-increasing generation, rejects a changed `range_id`). Verified via `./gradlew :range-replica:test` (5/5 passing, confirmed in the JUnit XML report) and `./gradlew build` (all modules, `BUILD SUCCESSFUL`).

## Acceptance criteria

- [x] Descriptor type matches the field set in the proto designs; unbounded end is represented structurally, not by a reserved byte sequence.
- [x] `range_id` is immutable for the life of the range; generation is monotonically increasing per descriptor.
- [x] Serialization round-trips losslessly and is covered by a unit test including the unbounded-end case.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0002 and [routing and control plane](../../architecture/02-routing-and-control-plane.md). |
| 2026-09-03 | implementer | Implemented | `RangeDescriptor`/`ReplicaDescriptor`/`DescriptorPhase`/`RangeDescriptorCodec` added to `range-replica`, matching `client-v1.proto`/`admin-v1.proto`'s actual field set (not the simplified architecture-doc pseudo-struct). `./gradlew :range-replica:test` (5/5) and `./gradlew build` both pass locally. Not yet independently audited. |
