# Assessment of review 007 — remaining decisions

> **Status:** proposed assessment for approval. This document evaluates review 007's comments and unresolved ADR work; it does not select the remaining mechanisms or product choices by itself.

- **Review assessed:** [007 — review of assessment 006 and Proposed ADR approval pass](007-adr-approval-pass-and-review-of-006.md)
- **Assessment date:** 2026-08-31
- **Scope:** non-blocking corrections attached to approved ADRs, feedback on ADRs 0007–0014, and the two approved but previously undrafted release-blocking decisions O1/O2
- **Method:** distinguish an accepted architectural direction from an accepted mechanism, verify cross-document effects, assign decision ownership and evidence, and preserve explicit approval boundaries

## Executive conclusion

Review 007 is well calibrated. Its approval of ADRs 0001, 0003, 0005, and 0006 is valid because each contains a durable direction even though some implementation choices remain open. Those ADRs can be Accepted without pretending that a particular process topology, Raft library, bounded-staleness clock, or distributed-transaction protocol has been chosen. ADR 0001's two wording corrections remove misleading lease and merge implications without changing its accepted boundary.

Review 007 is also correct not to accept ADRs 0007–0014. Those records intentionally commission decisions or define invariant/evidence bars but do not yet select the mechanism or product direction needed to satisfy them. Accepting a requirements record must not be used as a procedural shortcut around accepting and verifying the concrete protocol beneath it.

The two previously undrafted items are valid release blockers and now have named ownership:

- [ADR 0015](../adr/0015-bootstrap-discovery-and-authentication.md) owns initial trust, authority discovery, node enrollment, rotation, revocation, restore fencing, and disaster-recovery trust.
- [ADR 0016](../adr/0016-resource-limits-and-admission-contract.md) owns external/internal size and count limits, admission, amplification, rejection, and compatibility.

Both are Proposed commissioning records. Their creation does not select a signed-manifest protocol, identity provider, numerical size cap, or configuration model.

## Disposition summary

| Item | Verdict | Priority | Recommended disposition |
| --- | --- | --- | --- |
| ADR 0001 wording | **Valid, non-substantive correction** | P3 | Accept ADR 0001; use `read-consistency policy`; keep split ownership and explicitly defer merge. |
| ADR 0003 acceptance | **Valid durable direction** | P1 | Accept adapter isolation and evaluation gates; keep the library/version open. |
| ADR 0005 acceptance | **Valid durable direction with scoped dependency** | P0 | Accept explicit modes, no server default, and ReadIndex strong reads; keep ADR 0014 semantics Proposed. |
| ADR 0006 acceptance | **Valid durable scope decision** | P1 | Accept range-local atomicity and explicit cross-range rejection. |
| ADR 0007/0008 release semantics | **Valid ambiguity; clarify** | P0 | State that accepting requirements alone cannot lift a release block; require an accepted and verified mechanism. |
| Idempotency retry after revocation | **Valid cross-contract decision; keep open** | P0 | Jointly decide replay versus denial semantics, identity checks, audit behavior, and no-new-effect invariant. |
| ADR 0009/0012 coupling | **Valid dependency** | P1 | Resolve publication events before or jointly with allocator selection and benchmarks. |
| ADR 0010 concurrent backups | **Valid protocol gap** | P1 | Require an explicit serialization, queueing, or proven concurrent model; retain the full-duration barrier meanwhile. |
| ADR 0011 topology decision | **Valid product decision; no design defect** | P2 | Keep distinct-zone RF=3 until a product owner accepts named profiles and truthful tolerance claims. |
| ADR 0013 read-readiness evidence | **Valid benchmark addition** | P1 | Measure election-to-current-term-commit/read-readiness latency under shared storage pressure. |
| ADR 0014 `STALE` scope | **Valid API ambiguity** | P1 | Decide whether one age model covers `BOUNDED_STALENESS` and `STALE` or define separate `STALE` semantics. |
| O1 / ADR 0015 | **Valid P0 release blocker** | P0 | Review a complete trust protocol before exposed network clients or distributed node admission. |
| O2 / ADR 0016 | **Valid P0 release blocker** | P0 | Review enforceable limits before distributed writes or stable wire-size claims. |

## Accepted ADR directions

### ADR 0001 — Module and deployment boundaries

**Verdict: accept with the two proposed wording corrections.**

The module boundary is a real architectural commitment: client API, router, range replica, consensus adapter, storage, internal transport, and administration remain logically isolated even when co-located in one process. Standalone and embedded distributed packaging share the same semantic engine and cannot bypass invariants.

Changing `lease/read policy` to `read-consistency policy` is correct because accepted ADR 0005 chooses lease-free ReadIndex for V1 strong reads and defers leases. Removing merge from current range-replica transition ownership is also correct because range merging is deferred. Neither correction changes the decision's substance.

### ADR 0003 — Raft library selection

**Verdict: accept the adapter-isolated selection process, not a library.**

An ADR may accept a durable architecture and evidence gate while leaving the concrete dependency open. The `ConsensusAdapter` boundary, persistence/snapshot/membership capabilities, deterministic fault testing, and PreVote/equivalent requirement are committed directions. A library and version remain implementation choices that must pass those gates.

Acceptance does not authorize weakening a gate, embedding library types in public/state-machine contracts, or claiming a library has passed before evidence exists.

### ADR 0005 — Read consistency contract

**Verdict: accept with bounded-staleness explicitly dependent on ADR 0014.**

The durable decisions are explicit wire selection, rejection of `UNSPECIFIED`, no silent consistency downgrade, leader-only `LINEARIZABLE`/`SERIALIZABLE` service, ReadIndex/quorum confirmation for strong reads, current-term read readiness, and response metadata. Those directions are independently meaningful and testable.

Acceptance does not stabilize `max_age_ms` or `observed_age_ms`, choose an age model, or authorize leader leases. ADR 0014 remains the owner of those unresolved semantics.

### ADR 0006 — Transaction scope

**Verdict: accept.**

Range-local atomicity and `CROSS_RANGE_UNSUPPORTED` are concrete product/API decisions. Cross-range transactions remain deferred until a separate protocol defines coordination, isolation, recovery, splits, and retry semantics. No additional correction is required.

## Cross-cutting release blockers

### ADR 0007 and ADR 0008 — accepting requirements is not implementation approval

**Verdict: review 007 identifies a real status hazard, P0.**

Both ADRs contain valuable required invariants, but neither currently selects the mechanism needed for production. A future status change must not be interpreted as automatically lifting its release restriction. The release gate should require all three:

1. a concrete mechanism or contract is selected;
2. that mechanism satisfies the accepted invariants; and
3. required correctness/security/fault/compatibility tests verify it.

The mechanism may be incorporated into the same ADR before acceptance or accepted through a superseding/follow-on ADR. The record history must make clear which text is the actual committed protocol.

### Idempotency replay after authorization revocation

**Verdict: valid unresolved interaction, P0.**

An idempotency replay is not a new state-machine mutation, but returning the original result can disclose information or confirm prior access. Conversely, applying current authorization to every retry may make a previously valid indeterminate mutation impossible for the original caller to resolve after revocation. Either behavior can be defensible depending on the threat and API model; neither can remain implicit.

The accepted contract must define:

- which principal/session identity is bound to an idempotency record;
- whether only the same authenticated principal may resolve it;
- whether current authorization is evaluated before returning a retained result;
- whether denial conceals whether the original mutation committed;
- whether an administrative recovery/audit path can resolve the outcome;
- behavior after credential rotation, account disablement, namespace-policy change, and restore; and
- audit fields that distinguish original application, replay, denied replay, and fingerprint conflict.

**Recommendation:** resolve this jointly between ADR 0007 and ADR 0008. Until then, do not infer either “replay always wins” or “revocation always hides the result.” The invariant that no retry creates a new unauthorized effect is mandatory under either model.

## Coupled transition and backup decisions

### ADR 0009 and ADR 0012 — epoch allocation depends on publication events

**Verdict: valid coupling, P1.**

ADR 0012 decides which learner, joint-consensus, final-configuration, fencing, and descriptor events advance `descriptor_generation` and `routing_epoch`. ADR 0009 chooses how those epochs are allocated and persisted. Evaluating an allocator without the event model would use an invented churn/concurrency profile and could hide contention or crash-recovery requirements.

**Recommended sequence:**

1. define candidate ADR-0012 publication mappings and their safety proofs;
2. derive each mapping's epoch-producing events, transactional grouping, retry paths, and expected churn;
3. evaluate ADR-0009 allocator candidates against those events; and
4. accept the mapping and allocator together or in a clearly ordered pair with compatible recovery semantics.

This recommendation does not choose generation-bump timing or the allocator.

### ADR 0010 — concurrent backup coordination

**Verdict: valid protocol gap, P1.**

Even if each backup individually seals immutable snapshots, overlapping backups can contend for topology barriers, pins, operation leases, upload capacity, cleanup, credentials, and manifest publication. Implicit concurrency risks deleting a pin still owned by another operation or producing unclear coordinator recovery.

Reasonable candidates include:

- serialize all V1 `CreateBackup` operations;
- queue requests behind one active coordinator; or
- permit concurrent independent cuts with distinct pins, leases, quotas, cleanup ownership, and manifests.

**Recommendation:** require an explicit choice and failure tests. The current full-duration topology barrier remains authoritative; this assessment does not authorize early release or concurrent backup execution.

## Product and performance decisions

### ADR 0011 — production topology profiles

**Verdict: valid product decision, P2; no new design defect.**

The ADR already captures the necessary technical questions. Whether Stoneforge supports rack- or host-separated production profiles, and which availability language they may use, requires product ownership because it changes the supported operating envelope rather than merely correcting a protocol.

**Recommendation:** preserve three distinct zones for RF=3 data and metadata voters until named profiles, cardinality, validation, migration, and truthful failure tolerance are explicitly approved. One- and two-domain deployments remain unsafe/development or reduced-redundancy candidates, not implicit production profiles.

### ADR 0013 — time to read readiness under storage pressure

**Verdict: valid evidence addition, P1.**

A new leader cannot serve linearizable reads until it commits a current-term entry or proves an equivalent safe-read condition and applies through the safe index. Shared WAL, fsync, compaction, and device stalls can therefore extend an availability-visible read-unready interval even when election itself succeeds.

The benchmark must report at least:

- election start and leader establishment;
- current-term no-op/entry proposal, durable append, quorum commit, and local apply times;
- transition to linearizable-read-ready;
- `RETRY_LATER` duration/rate during the interval;
- simultaneous hot/cold range storage and transport pressure; and
- p50/p95/p99/p99.9 distributions and worst observed stalls.

Review 007 explicitly approves ADR 0013's already-applied historical reconciliation: ADR 0004 no longer unconditionally fixes the physical Raft-log placement, while its RocksDB state-machine durability and atomic-apply decisions remain Accepted. That narrow reconciliation is effective even though ADR 0013 remains Proposed because the replacement backend and I/O-isolation mechanism are still unselected.

This evidence contributes to backend and isolation selection. It does not by itself mandate a dedicated log engine or physical device.

### ADR 0014 — age metadata for `STALE`

**Verdict: valid API-scope ambiguity, P1.**

`observed_age_ms` is carried by the shared response header, while the architecture describes it for both bounded-staleness and stale reads. A bounded-staleness admission model may require proof stronger than a best-effort diagnostic on an unconstrained `STALE` read. Reusing one field name for two undefined meanings would be misleading.

The accepted decision must choose one of these shapes or another precise contract:

1. one rigorously defined age measurement applies to both modes, but only bounded-staleness uses it as an admission bound;
2. `STALE` returns the same measurement only when provable and otherwise reports structural absence/unknown; or
3. `STALE` uses a separately named/defined best-effort diagnostic, potentially requiring a wire change before stabilization.

**Recommendation:** decide this before stabilizing the field. No interpretation is selected here, and `LINEARIZABLE` remains clock-independent.

## Newly commissioned release blockers

### ADR 0015 — bootstrap discovery and authentication

**Verdict: valid named P0 decision.**

This is an authority-establishment protocol, not deployment boilerplate. Ordinary mTLS answers “who presented this credential under this trust chain”; it does not by itself prove that the trust chain, endpoint list, cluster identity, metadata authority, restore epoch, or enrollment action is the one intended by the operator/client.

The proposed ADR correctly requires initial client authority validation, first metadata-voter formation, node addition/replacement, unknown-replica bootstrap, rotation, revocation, restore fencing, and metadata-quorum recovery. Review must compare candidate mechanisms and explicitly model compromised or stale bootstrap material.

Creation of ADR 0015 does not accept the signed bootstrap manifest currently sketched in the runbook. Exposed network clients and distributed node admission remain blocked until a concrete protocol is accepted and verified.

### ADR 0016 — resource limits and admission

**Verdict: valid named P0 decision.**

Limits affect safety and liveness across decoding, memory allocation, consensus entries, WAL/log persistence, atomic apply, idempotency records, scans, snapshots, retries, and multiplexed peer fairness. Per-field limits alone are insufficient because many individually valid elements can exceed a total operation or response budget.

The proposed ADR correctly requires encoded and aggregate bounds, pre-proposal admission, internal message bounds, amplification accounting, mixed-version behavior, and explicit rejection. Numerical values require measurements against a reference deployment and compatibility model.

Creation of ADR 0016 does not accept any cap or configuration mechanism. Distributed writes and stable size/rejection contracts remain blocked until a concrete limit set is accepted and verified.

## Recommended staged decision queue

### Stage A — authority and externally visible safety

1. Select and verify ADR 0015's bootstrap trust and node-enrollment protocol.
2. Select ADR 0008's authorization enforcement/propagation mechanism together with ADR 0007's idempotency-after-revocation rule.
3. Select ADR 0007's retention, GC, post-expiry, pressure, snapshot, and split-handoff mechanism.
4. Select ADR 0016's resource limits, admission layers, rejection semantics, and compatibility model.
5. Select ADR 0014's age model and `STALE` scope before stabilizing the fields.

### Stage B — transition and recovery protocols

6. Resolve ADR 0012's reconfiguration publication mapping and ADR 0009's allocator as a sequenced pair.
7. Complete ADR 0010's sealed-snapshot and concurrent-backup coordination protocol before changing the current barrier.

### Stage C — supported product envelope and implementation mechanisms

8. Obtain product approval for ADR 0011 topology profiles.
9. Use ADR 0013 evidence, including read-readiness latency, to select the least sufficient log/I/O-isolation mechanism.
10. Select the `Exchange` scheduler and numerical queue/message caps consistently with ADR 0016 evidence.

## Approval boundary

Approval of this assessment should authorize the ADR/status/documentation work described above. It should **not** by itself:

- select a bootstrap trust anchor, signing format, certificate authority, enrollment service, redirect-proof format, or disaster-recovery authority;
- accept any key, value, batch, scan, Raft-entry, envelope, queue, or snapshot numerical limit;
- choose whether an idempotent result is returned or denied after authorization revocation;
- select an idempotency horizon, GC mechanism, post-expiry error, session model, or pressure policy;
- select authorization policy syntax, credential claims, propagation, cache invalidation, or public wire fields;
- select a routing-epoch allocator or descriptor-generation/epoch publication timing;
- permit concurrent backups or release the topology barrier early;
- authorize rack/host production profiles or reduced-domain availability claims;
- select a Raft-log backend, queue/admission design, RocksDB tuning, or physical-device topology;
- define `observed_age_ms` for either bounded-staleness or stale reads;
- freeze new protobuf fields or error reason tokens; or
- treat the creation or acceptance of a requirements record as evidence that its concrete mechanism is implemented or verified.

ADRs 0001, 0003, 0005, and 0006 are Accepted architectural directions. ADRs 0007–0016 remain Proposed until their respective mechanism or product decisions satisfy their stated evidence and approval requirements.
