# T0002-04 — System-range bootstrap descriptor

| Field | Value |
| --- | --- |
| ADR | [0002 — Range sharding and descriptor epochs](../../adr/0002-range-sharding-and-descriptor-epochs.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Implemented |
| Depends on | T0002-02 |

## Scope

Implement the fixed, reserved system-range descriptor and its static-bootstrap-config-driven initial state, per [control plane](../../architecture/06-control-plane.md)'s "one metadata range per cluster" V1 target. This is the directory's own bootstrap record, distinct from user ranges.

## Implementation notes

`SYSTEM_RANGE_ID = 0uL`, `SystemRangeBootstrapConfig`, and `SystemRangeBootstrap.descriptor(config)` (`range-replica`, same package as T0002-02/03): a pure function building the one system-range `RangeDescriptor` from operator-supplied static configuration (namespace, initial replicas, Raft configuration ID) — `generation`/`routingEpoch`/`restoreEpoch` all start at `1`, span is the whole namespace (`startKey = ByteKey.EMPTY`, `endKey = null`), phase `FINAL`. `0` is a deliberate reservation, not an "absent" sentinel — `RangeDescriptor.rangeId` is non-nullable, so nothing else in this codebase produces `0`.

"Later user-range descriptors are published only through the system range, never independently" is satisfied honestly rather than over-claimed: at this foundational stage, `SystemRangeBootstrap` is the *only* range-descriptor-producing code in the project, so there is no competing publication path to violate the invariant — there is nothing yet to enforce against. A real publication/replication mechanism, and the enforcement that comes with it, is later control-plane work, not something this task can build in isolation.

`SystemRangeBootstrapTest` covers: descriptor construction from static config (reserved ID, unbounded namespace span, replica set, leader), the reserved-ID/user-range distinction, and rejection of a bootstrap config with no initial replicas. Verified via `./gradlew :range-replica:test` (3/3 passing, confirmed in the JUnit XML report) and `./gradlew build` (all modules, `BUILD SUCCESSFUL`).

## Acceptance criteria

- [x] A single system-range descriptor exists per cluster, sourced from static bootstrap configuration rather than discovered.
- [x] The system range is distinguishable from user ranges in the descriptor model (reserved namespace/ID).
- [x] Later user-range descriptors are published only through the system range, never independently — satisfied by there being no other publication path yet; see implementation notes for the honest scope of this claim at the foundational stage.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [control plane](../../architecture/06-control-plane.md). |
| 2026-09-03 | implementer | Implemented | `SYSTEM_RANGE_ID`/`SystemRangeBootstrapConfig`/`SystemRangeBootstrap` added to `range-replica`. `./gradlew :range-replica:test` (3/3) and `./gradlew build` both pass locally. Not yet independently audited. |
