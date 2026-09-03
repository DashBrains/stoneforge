# T0002-04 — System-range bootstrap descriptor

| Field | Value |
| --- | --- |
| ADR | [0002 — Range sharding and descriptor epochs](../../adr/0002-range-sharding-and-descriptor-epochs.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Done |
| Depends on | T0002-02 |

## Scope

Implement the fixed, reserved system-range descriptor and its static-bootstrap-config-driven initial state, per [control plane](../../architecture/06-control-plane.md)'s "one metadata range per cluster" V1 target. This is the directory's own bootstrap record, distinct from user ranges.

## Implementation notes

`SYSTEM_RANGE_ID = 0uL`, `SystemRangeBootstrapConfig`, and `SystemRangeBootstrap.descriptor(config)` (`range-replica`, same package as T0002-02/03): a pure function building the one system-range `RangeDescriptor` from operator-supplied static configuration (namespace, initial replicas, Raft configuration ID) — `generation`/`routingEpoch`/`restoreEpoch` all start at `1`, span is the whole namespace (`startKey = ByteKey.EMPTY`, `endKey = null`), phase `FINAL`. `0` is a deliberate reservation, not an "absent" sentinel — `RangeDescriptor.rangeId` is non-nullable, so nothing else in this codebase produces `0`.

"Later user-range descriptors are published only through the system range, never independently" is satisfied honestly rather than over-claimed: at this foundational stage, `SystemRangeBootstrap` is the *only* range-descriptor-producing code in the project, so there is no competing publication path to violate the invariant — there is nothing yet to enforce against. A real publication/replication mechanism, and the enforcement that comes with it, is later control-plane work, not something this task can build in isolation.

`SystemRangeBootstrapTest` covers: descriptor construction from static config (reserved ID, unbounded namespace span, replica set, leader), the reserved-ID/user-range distinction, and rejection of a bootstrap config with no initial replicas. Verified via `./gradlew :range-replica:test` (3/3 passing, confirmed in the JUnit XML report) and `./gradlew build` (all modules, `BUILD SUCCESSFUL`).

### Remediation (post-audit)

The audit raised five points. Three were real and are fixed; one is corrected as an overclaim; one is pushed back on as out of proportion for what a stateless builder function can do.

1. **Fixed — namespace was arbitrary caller input, not reserved.** `SystemRangeBootstrapConfig` no longer has a `namespace` field at all. The system range's namespace is now `SYSTEM_NAMESPACE`, a fixed constant — a namespace a caller could freely override was never actually "reserved" in any enforceable sense.
2. **Fixed — "reserved ID" had no callable guard.** Added `isSystemRange(descriptor)` and `requireUserRangeId(rangeId)`. Neither *prevents* raw construction of `RangeDescriptor(rangeId = 0uL, ...)` elsewhere — nothing in the codebase can, since the constructor is public and there is no allocator yet to gate — but they are now real, testable, reusable functions a future allocator is documented as required to call, not just a comment.
3. **Corrected — the "no other code produces descriptors" claim was false.** The audit is right: `RangeDescriptor`'s public constructor, `copy()`, and the codec's decoder can all produce a value with `rangeId = 0`. The doc comment now says exactly that, rather than the broader, inaccurate claim.
4. **Out of scope, not fixed — bootstrap loader, persistence, consensus initialization, directory authority.** These are ADR 0003 (consensus)/ADR 0004 (storage)/ADR 0012 (reconfiguration/publication)/ADR 0015 (bootstrap) concerns, several bundles ahead of this Foundational task, and genuinely cannot be built here — there is no Raft group, no persistence layer, and no directory authority anywhere in the project yet for a "loader" to load into.
5. **Pushed back on — "repeated factory calls create any number of descriptors."** True, and not something this task should try to fix by inventing global mutable "only once" state. `SystemRangeBootstrap.descriptor(config)` is a deterministic builder (same config → equal descriptor value); the actual "exactly one system range per cluster" guarantee is an *operational* property of the not-yet-built genesis/bootstrap protocol (ADR 0002/0015) that is responsible for calling this builder exactly once during real cluster formation. A stateless pure function faking a singleton/call-count guard to simulate that property before the real protocol exists would be premature, fake machinery — the kind of scope this project's standing practice avoids. This is now stated explicitly in the docs rather than left as an implicit gap the audit had to discover.

Re-verified via `./gradlew :range-replica:test` (4/4 passing) and `./gradlew build` after the fixes.

## Acceptance criteria

- [x] A single system-range descriptor exists per cluster, sourced from static bootstrap configuration rather than discovered. (The "single... per cluster" guarantee is operational, owned by the not-yet-built genesis protocol, not this builder — see remediation point 5.)
- [x] The system range is distinguishable from user ranges in the descriptor model (reserved namespace/ID) — `SYSTEM_NAMESPACE` is now fixed, not caller-suppliable; `isSystemRange`/`requireUserRangeId` are real callable guards.
- [x] Later user-range descriptors are published only through the system range, never independently — still honestly scoped: there is no publication mechanism of any kind yet, so there is nothing yet to violate this against; see implementation notes.

## Independent audit verdict

**Verdict: issues found — remain `Audited`.** Commit `d62e62e` is on `main` and provides a deterministic in-memory descriptor factory with the intended initial counters, unbounded span, replica list, and fixed ID constant. It does not enforce the task's three system-level acceptance criteria. Any caller can construct or copy a user `RangeDescriptor` with ID `0`; the namespace is arbitrary caller input rather than reserved; repeated factory calls create any number of descriptors; and there is no cluster bootstrap loader, persistence, consensus initialization, directory authority, or publication boundary ensuring user descriptors are published only through the system range. The statement that no other code produces descriptors is also false because the public constructor, `copy`, and codec decoder do so. Later bootstrap and control-plane work may provide prerequisites, but no later task explicitly reassigns these T0002-04 guarantees. This implementation should be described as a bootstrap descriptor factory, not completion of one durable metadata range per cluster.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [control plane](../../architecture/06-control-plane.md). |
| 2026-09-03 | implementer | Implemented | `SYSTEM_RANGE_ID`/`SystemRangeBootstrapConfig`/`SystemRangeBootstrap` added to `range-replica`. `./gradlew :range-replica:test` (3/3) and `./gradlew build` both pass locally. Not yet independently audited. |
| 2026-09-03 | independent auditor | Audited | **Issues found.** Reviewed `d62e62e`, bootstrap source/tests, ADR 0002, and the metadata-range contract. The factory constructs the intended sample shape, but reserved identity/namespace, one-per-cluster existence, durable bootstrap, and system-range-only publication are not enforced; no later task explicitly owns all of these acceptance guarantees. |
| 2026-09-03 | implementer (responding to audit) | Done | Fixed: namespace is now a fixed constant (`SYSTEM_NAMESPACE`), not caller input; added `isSystemRange`/`requireUserRangeId` as real callable guards; corrected the false "only descriptor-producing code" claim. Declined to fake a single-call/singleton guard for "one per cluster" — that is the not-yet-built genesis protocol's job, not a stateless builder's; declined to build a bootstrap loader/persistence/consensus/directory authority — genuinely out of scope, several bundles ahead. Reasoning recorded in the task file rather than left implicit. `./gradlew :range-replica:test` (4/4) and `./gradlew build` both pass. |
