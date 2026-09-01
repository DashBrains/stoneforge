# Assessment of review 005 — open decisions

> **Status:** proposed assessment for approval. This document evaluates unresolved choices identified by review 005; it does not select those choices or change the authoritative design by itself.

- **Review assessed:** [005 — post-change design review and assessment of 004](005-post-change-review-and-assessment-of-004.md)
- **Assessment date:** 2026-08-29
- **Scope:** items explicitly marked **To be discussed**, mechanism choices beneath **Approved (process)** findings, and Part A's remaining open-decision triage
- **Method:** verify the current authority, distinguish an approved requirement or ADR commission from an accepted mechanism, evaluate product and operational consequences, and preserve a strict approval boundary

## Executive conclusion

Review 005 correctly approves substantial protocol requirements while leaving several mechanisms unresolved. Its two explicit discussion items remain open:

- **A8 topology profiles** is a product and availability-contract decision. The current distinct-zone RF=3 rule must remain authoritative until a profile ADR is accepted.
- **T5 I/O isolation** needs benchmark evidence. The ADR 0004/document 05 contradiction can be reconciled now, but a dedicated log engine, queue policy, or device layout must not be selected by review alone.

Several items marked Approved or Approved (process) also contain a deliberately unselected mechanism. Proposed ADRs can own those decisions without pretending they are accepted: routing-epoch allocation, backup seal/release, joint-consensus publication, bounded-staleness time semantics, and the Raft-log backend. Likewise, the approved peer-dispatch and transport-fairness requirements do not choose transition-specific rejection rules, bootstrap authorization, scheduler architecture, or numerical caps.

Review 005's Part A follow-through also exposes two safety-relevant open callouts worth triaging. Bootstrap discovery/authentication should be elevated to a named release-blocking security decision. Key/value/batch/scan limits are also release-blocking before distributed writes, but they may be resolved by an API/resource-limits ADR or authoritative capacity contract rather than a standalone protocol.

## Disposition summary

| Item | Verdict | Priority | Recommended disposition |
| --- | --- | --- | --- |
| A8. Production topology profiles | **Valid product-scope decision; keep open** | P2 | Retain distinct-zone RF=3. Review ADR 0011 before authorizing any rack/host production profile or reduced-domain claim. |
| T5. Raft-log and I/O-isolation mechanism | **Valid evidence-dependent decision; keep open** | P2 | Reconcile authority through ADR 0013 now; benchmark shared-instance interference before selecting backend, queues, quotas, tuning, or device isolation. |
| A5. Routing-epoch allocation | **Requirement approved; mechanism still open** | P2 | Use ADR 0009 to choose and prove one atomic allocation model. Keep one metadata range/global epoch meanwhile. |
| A6b. Backup barrier release | **Availability direction valid; protocol still open** | P1 | Use ADR 0010 to prove sealed snapshot pinning, cleanup, topology interaction, crash recovery, manifest closure, and restore safety. |
| T3. Reconfiguration publication mapping | **Specification required; exact mapping still open** | P1 | Use ADR 0012 to select generation/configuration-ID timing and per-phase descriptor meaning before membership automation. |
| T4. Peer dispatch exceptions/bootstrap | **Baseline layering approved; edge protocol open** | P1 | Preserve three layers; separately decide authorized bootstrap and any transition-specific descriptor/epoch rejection. |
| T6. Exchange scheduling implementation | **Outcome approved; mechanism and limits open** | P1 | Benchmark and select the least complex scheduler/stream arrangement meeting bounded control progress. |
| N1. Bounded-staleness time model | **Client contract incomplete; model open** | P1 | Review ADR 0014 and choose local evidence age or a rigorously clocked safe-time/value-age model. |
| O1. Bootstrap discovery and authentication | **Should be elevated to a named release blocker** | P0 | Create a security/bootstrap trust ADR before exposing network clients or admitting nodes. |
| O2. Key/value/batch/scan limits | **Release-blocking resource contract** | P1 | Define enforceable limits and amplification accounting before commands enter Raft; ADR or authoritative API-capacity decision is appropriate. |
| Existing ADR 0007/0008 choices | **Already correctly open and release-blocking** | P0/P1 | Preserve their current approval boundaries; do not fold their mechanisms into this assessment. |

## Explicit discussion items

### A8 — Production topology profiles

**Verdict: remain To be discussed, P2.**

The current authority is unambiguous:

- RF=3 data voters use one voter per zone;
- unavailable zones leave a range under-replicated rather than weakening placement;
- racks are an additional anti-affinity label, not a substitute production profile;
- metadata voters occupy distinct zones and avoid shared bootstrap storage; and
- `UnsafeTopology` explicitly covers single-node/co-located deployments.

The corpus does not implement configurable failure-domain profiles. Phrases such as “zones or equivalent failure domains” in operational prose do not define cardinality, readiness, advertised tolerance, or migration semantics, and therefore are not existing support for rack/host production placement.

Supporting three independent racks or hosts can be a legitimate on-premises product choice. It cannot claim zone-loss tolerance, and label accuracy is operator-provided rather than physically discovered. A profile decision therefore changes bootstrap, readiness, repair, drain, placement, status output, SLO wording, and failure testing.

**Recommended decision process:** review [ADR 0011](../adr/0011-production-topology-profiles.md) with explicit proposals for:

1. named production-supported profiles rather than an arbitrary free-form level;
2. data and metadata voter cardinality/anti-affinity per profile;
3. exact advertised failure tolerance;
4. missing, duplicate, stale, or dishonest label behavior;
5. shared-storage restrictions;
6. one- and two-domain classification;
7. migration and rollback; and
8. domain-loss, label-error, bootstrap, repair, and drain tests.

**Recommendation:** keep the current distinct-zone baseline until that product decision is approved. A future profile must remain fail-closed and must never infer independent failure domains from packaging or hostnames.

### T5 — Raft-log backend and I/O isolation

**Verdict: reconcile authority now; keep the mechanism open pending evidence, P2.**

Accepted ADR 0004 historically placed `raft_log` in the node's RocksDB database, while architecture document 05 treated the backend as open. Because accepted ADRs are historical records, silently editing ADR 0004 to say the opposite would be invalid. A follow-on ADR is the correct reconciliation mechanism. ADR 0013 now explicitly supersedes only the unconditional physical placement while preserving RocksDB state-machine durability and logical separation.

The performance concern is real but configuration- and hardware-dependent. One RocksDB instance can couple unrelated ranges through WAL, write stalls, compaction, fsync queues, and device contention. That can increase Raft acknowledgement and heartbeat latency, but it is not by itself a demonstrated consensus safety failure. Network fairness from T6 also cannot eliminate a storage stall.

**Required evidence before selection:**

- hot/cold ranges sharing a node;
- compaction, WAL, fsync, snapshot, and repair pressure;
- Raft append acknowledgement p99/p99.9;
- heartbeat/vote delay and election churn;
- replication/apply lag;
- RocksDB stall time and device queue depth;
- restart, truncation, corruption, and disk-full behavior; and
- operational/migration complexity.

**Candidate mechanisms:** bounded admission and per-range queues, quotas, RocksDB tuning/priorities, a separate Raft-log engine, and—only if evidence requires it—physical-device isolation. The accepted decision should choose the least sufficient combination and define fsync, truncation, recovery, capacity, observability, migration, and rollback semantics.

## Mechanisms beneath approved process items

### A5 — Routing-epoch allocation

The requirement for atomic descriptor/epoch publication is approved; the allocator is not. Reasonable candidates include using the committed metadata revision directly or allocating a value inside the same metadata transaction. Either must prove monotonic non-reuse, multi-descriptor publication, unknown-response retry, leader change, snapshot/recovery, and restore behavior.

**Recommendation:** review ADR 0009. Retain one metadata range and the global epoch while the decision is open. Reopen metadata sharding or epoch removal only after failure against an accepted churn SLO.

### A6b — Backup seal and barrier release

The current full-duration barrier is safe and remains authoritative. Early release is acceptable only after every referenced range has durably sealed and pinned an immutable snapshot and metadata can prove the original cut remains restorable despite later topology changes.

**Recommendation:** review ADR 0010 as a protocol, not a sketch. Approval must cover partial sealing, coordinator/leader loss, pin ownership, bounded cleanup, split/move/repair/drain/restore interactions, source deletion, manifest completion, and split-after-release-before-upload restoration.

### T3 — Reconfiguration publication

The range Raft log is authoritative for `ConfigJoint` and `ConfigFinal`; metadata intent cannot alter quorum. What remains open is the external mapping: `raft_configuration_id`, intermediate descriptor contents, generation/epoch bump timing, what a matching client generation proves, and crash reconciliation.

**Recommendation:** review ADR 0012 before automated reconfiguration ships. Do not add a client protobuf field unless the selected mapping proves clients need it.

### T4 — Transition-specific peer dispatch and bootstrap

The approved baseline is sound: transport validates identity/cluster/restore epoch/version/target/tombstone; the consensus adapter applies term/log rules; range/snapshot code validates serving assignment, manifest, lifecycle, and operation lease. Descriptor staleness alone cannot blanket-drop catch-up traffic for a known assigned replica.

Open details include:

- how an unknown local replica is securely bootstrapped;
- which metadata proof authorizes creating its local replica instance;
- whether any specific transition can safely reject by generation/epoch;
- final lease validation at activation/promotion/finalization; and
- cleanup after removal or aborted bootstrap.

These should be decided with ADR 0012 and the future bootstrap-trust decision rather than inferred from envelope fields.

### T6 — Exchange fairness mechanism

Bounded envelopes/batches, bounded global and per-range queues, fair scheduling, and bounded heartbeat/vote progress are approved requirements. The design does not yet choose priority interleaving, a reserved control stream, multiple streams, or another scheduler. Snapshot bytes use `TransferSnapshot`, though connection, CPU, network, and storage contention remain shared concerns.

**Recommendation:** use hot/cold interference measurements to choose the simplest mechanism meeting a defined control-progress objective. Numerical caps belong to a measured implementation profile, not this assessment.

### N1 — Bounded-staleness time semantics

The field names currently support two materially different contracts:

- **local evidence age:** clock-independent elapsed time since this replica observed qualifying leader/commit evidence; or
- **actual value age/safe time:** stronger cross-node meaning requiring timestamp authority, clock-skew and delay bounds, and a conservative safe-time formula.

Local evidence age is operationally simpler and consistent with avoiding clock assumptions, but is weaker than many readers will infer from `max_age_ms`. Actual value age is more intuitive but adds a distributed-time dependency and more rejection under uncertainty.

**Recommendation:** review ADR 0014 and explicitly name the selected contract. Define conjunction with `max_index_lag`, zero bounds, stale/unknown commit knowledge, partition behavior, and response semantics. Until acceptance, the proto fields remain proposed and unstable; `LINEARIZABLE` remains clock-independent through ReadIndex.

## Triage of remaining open-decision callouts

### O1 — Bootstrap discovery and authentication

**Verdict: elevate to a named P0 release blocker.**

Routing document 02 says that without a signed or bootstrap-pinned system-range endpoint and mutual node authentication, a client cannot distinguish a valid redirect from topology spoofing. Security document 09 defines mTLS identities but does not fully specify initial trust acquisition, endpoint rotation, first-node enrollment, unknown-replica bootstrap, or recovery trust after quorum loss.

This is a correctness boundary for authority discovery, not routine configuration. Before any exposed distributed service, a dedicated security/bootstrap ADR should define trust anchors, initial metadata voter enrollment, client bootstrap validation, node replacement, endpoint/certificate rotation, restore-epoch integration, compromise/revocation, and disaster recovery.

### O2 — Key/value/batch/scan limits

**Verdict: release-blocking P1 resource contract; dedicated ADR optional.**

Commands must be bounded before entering Raft because request size affects message framing, log/WAL amplification, memory, apply latency, snapshots, scans, retries, and transport fairness. An unbounded value or batch can defeat otherwise correct admission and queue limits.

The decision should define maximum encoded key, value, mutation, batch operation count/bytes, scan request/response/page size, and internal Raft entry/envelope sizes; rejection semantics; compatibility; and whether limits are cluster format constraints or configurable policy. It should use measured amplification and remain consistent with T6's bounded messages. This may live in one resource-limits ADR or an authoritative API/capacity section, but it must be accepted before distributed writes are enabled.

## Existing open ADRs preserved

ADR 0007 still owns the idempotency horizon, GC, post-expiry outcome, pressure behavior, snapshot representation, and split handoff. ADR 0008 still owns authorization enforcement/propagation, policy and credential details, and wire integration. Their release blockers remain valid and are not broadened or resolved by this assessment.

## Recommended staged decision queue

### Stage A — client and authority contracts

1. Accept or revise ADR 0014's bounded-staleness model.
2. Create and review the bootstrap discovery/authentication ADR.
3. Define key/value/batch/scan and encoded-entry limits.
4. Continue ADR 0007 and ADR 0008 to accepted, tested contracts.

### Stage B — transition protocols

5. Accept a routing-epoch mechanism in ADR 0009.
6. Accept the reconfiguration publication mapping in ADR 0012.
7. Accept the backup seal/release protocol in ADR 0010 before changing barrier timing.
8. Complete transition-specific peer bootstrap and lease-finalization rules.

### Stage C — product scope and performance mechanisms

9. Decide supported topology profiles through ADR 0011.
10. Select the Raft-log/I/O-isolation mechanism through ADR 0013 after benchmark evidence.
11. Select the `Exchange` scheduler and numerical limits from hot/cold interference evidence.

## Approval boundary

Approval of this assessment should authorize the ADR and evidence work above. It should **not** by itself:

- authorize rack- or host-level production profiles, reduced-domain availability claims, or relaxed zone anti-affinity;
- select a Raft-log backend, queue/admission mechanism, RocksDB tuning, or physical-device layout;
- select the routing-epoch allocator;
- release the backup topology barrier early;
- select descriptor-generation or `raft_configuration_id` timing across joint consensus;
- define transition-specific peer rejection or unknown-replica bootstrap;
- select a transport scheduler or numerical queue/message caps;
- define `max_age_ms` as local evidence age or actual value age;
- resolve ADR 0007 or ADR 0008's mechanisms;
- freeze new protobuf fields or error tokens; or
- mark every remaining Open callout as a release blocker without individual evidence.

The proposed ADRs created alongside this assessment are ownership and review artifacts. Their `Proposed` status records that the mechanism or product choice remains unaccepted.
