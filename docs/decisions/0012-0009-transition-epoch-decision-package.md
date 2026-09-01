# Decision package: 0012/0009 transition publication and routing epochs

> **Disposition:** **Gate-A decision complete.**
>
> This package recommends a concrete joint design, approved by the project owner and independently reviewed; it does not change either owning ADR. ADR 0012 and ADR 0009 remain **Proposed**, their release blocks remain in force, and all evidence in this package is **planned**.

## 1. Decision identity

- **Owning ADRs:** [ADR 0012 — Reconfiguration publication and fencing](../adr/0012-reconfiguration-publication-and-fencing.md) and [ADR 0009 — Routing epoch allocation](../adr/0009-routing-epoch-allocation.md)
- **Package:** 0012/0009 transition-epoch decision package
- **Date:** 2026-08-31 (revised)
- **Package author:** Documentation working draft
- **Decision owner:** Project owner/maintainer
- **Required domain approvers:** Project owner/maintainer, applying control-plane/distributed-systems and client-contract judgment directly rather than through separate named roles
- **Independent Gate-A reviewer:** This review chain (see [review 018](../reviews/018-independent-gate-a-review-and-chain-closure.md) and its follow-on) — did not author this package and is not the decision owner
- **Current disposition:** Gate-A decision complete.

## 2. Blocked claim

The following claims remain blocked:

- ADR 0012: automated membership/reconfiguration semantics and directory publication reconciled with committed joint consensus;
- ADR 0009: a complete metadata-directory implementation with an atomic, recoverable routing-epoch allocator.

Accordingly, membership automation must not be enabled, and the metadata directory must not be treated as complete. This package cannot clear either release block; only Gate B can do that.

## 3. Preserved current behavior

Until Gate B acceptance, the current authoritative direction remains:

- the range Raft log, not metadata intent, is authoritative for active quorum membership;
- no client-visible intermediate reconfiguration mapping is implied by the architecture;
- descriptor publication and its advertised routing epoch must be atomic;
- the Gate-A-selected epoch mechanism is not implemented or accepted, and no implementation may claim it is normative before Gate B;
- requests are fenced by range identity, descriptor generation, and routing epoch as described in [Routing and control plane](../architecture/02-routing-and-control-plane.md).

## 4. Dependencies

- ADR 0012 and ADR 0009 are the B1 joint bundle and must be accepted together or in the stated order; the 0012 transition mapping constrains every epoch-producing event.
- This design relies on the existing one-system-range V1 metadata authority from ADR 0002 and on committed Raft `ConfigJoint`/`ConfigFinal` semantics from [Replication and membership](../architecture/03-raft-replication-and-membership.md).
- Request rejection/retry depends on the retained-idempotency contract commissioned by ADR 0007; it must not create duplicate mutation effects.
- Client and node trust for directory reads and redirects remains blocked by ADR 0015. This package does not make unauthenticated metadata authority safe.
- Split/lifecycle publication must remain consistent with [Range lifecycle and splits](../architecture/04-range-lifecycle-and-splits.md). This package governs membership transition publication, not a replacement split protocol.

## 5. Non-negotiable constraints

The selected implementation must preserve every owning-ADR requirement:

1. The committed range Raft configuration is the only source of truth for quorum; metadata intent cannot alter it.
2. The directory never advertises a replica as safely serving before the range protocol permits it.
3. A stale client cannot successfully use an old descriptor to reach a removed replica after finalization.
4. Crash, retry, restart, snapshot restore, and either leader change converge intent to the committed configuration without replaying an unrelated configuration change.
5. At most one unfinalized voter-set transition exists per range.
6. A descriptor update and the `routing_epoch` it advertises commit atomically in the system range.
7. Epochs are globally monotonic and non-reused within a restore epoch; overflow is a controlled administrative stop, not wraparound.
8. One metadata transaction may publish multiple descriptors under one epoch only when they form one atomic directory view.
9. Metadata sharding or removing the global epoch needs measured failure against an accepted reference-topology SLO and a superseding ADR.

## 6. Alternatives

| Candidate | Summary | Rejected / retained tradeoff |
| --- | --- | --- |
| A. Publish only after `ConfigFinal`; epoch = metadata revision | Hide every intermediate configuration; use the system-range commit revision as epoch. | Simple, but gives no directory representation of committed joint membership and delays removal fencing visibility. It also makes metadata revisions unrelated to routing changes consume externally visible epoch values. Not recommended. |
| B. **Recommended: phase-published descriptors plus transaction-local epoch** | Persist reconfiguration intent; publish learner preparation and committed joint/final phases with explicit serving/fencing roles. Allocate one epoch in the same system-range transaction that changes one or more descriptors. | More durable workflow state and transition tests, but directly maps the Raft truth to the directory and permits only routing-relevant commits to advance the epoch. |
| C. Transaction-local epoch with no intermediate descriptor publication | Allocate atomic epochs but keep current descriptor until finalization. | Solves allocator mechanics only; leaves matching-generation meaning, joint configuration observability, and learner/removal fences underspecified. Not recommended. |
| D. Per-range epochs or timestamp epochs | Avoid one global allocator. | Cannot express an atomic multi-descriptor routing cut, creates clock/ordering ambiguity, and contradicts the V1 global-epoch direction. Rejected. |
| E. Retain current non-selection indefinitely | Keep all present documents as requirements only. | Safest until evidence exists, and remains the operative behavior before Gate B, but does not unblock the stated claims. Not a product direction. |

## 7. Decision criteria

Candidates are evaluated against: committed-quorum safety; no serving advertisement before eligibility; stale-route fencing; crash/unknown-response convergence; atomic multi-descriptor routing views; client-cache simplicity; restore and overflow safety; bounded operator recovery; implementation and operational observability; wire/durable compatibility; and measured control-plane churn under the reference topology. No universal operations-per-second target is assumed before evidence.

## 8. Selected direction

**Gate-A selected direction: candidate B, a committed-phase publication workflow with a transaction-local, globally monotonic routing-epoch allocator.**

### 8.1 Durable workflow and source of truth

For each range, the system range stores a durable `ReconfigurationIntent` keyed by `(range_id, transition_id)`: target configuration, phase, expected prior `raft_configuration_id`, and the committed configuration identity/index observed from the range. It is an orchestration record only. The range Raft log remains authoritative for `ConfigJoint` and `ConfigFinal`.

`transition_id` is a unique administrative-operation identity. A conditional metadata mutation may advance only the intent whose expected prior configuration matches the reported committed range configuration. A reconciler reads the range's committed configuration after every retry, leader change, restart, or unknown response and either advances the same intent, records it complete, or reports a conflict; it never emits a new configuration entry merely to make metadata look current.

### 8.2 Descriptor phase mapping

| Range fact / workflow phase | Published descriptor meaning | Generation / epoch action |
| --- | --- | --- |
| Learner assigned and catching up; no committed voter transition | Learner may appear with role `LEARNER`, `serving=false`; voters remain the committed old voters. It is never selectable for quorum-serving traffic. | Publish only if routing/authority-visible descriptor fields change; increment descriptor generation and allocate one epoch atomically. |
| `ConfigJoint(old,new)` committed | `raft_configuration_id` identifies that exact committed joint configuration. Old and new voters may appear, but a removed-in-final voter is `DRAINING`, `serving=false` for new routed traffic. Serving candidates are only replicas permitted by the range protocol. | Publish the joint view atomically; increment generation and allocate epoch. A matching generation proves only this exact committed joint configuration and descriptor role set, not final membership. |
| `ConfigFinal(new)` committed | `raft_configuration_id` identifies exact final configuration. Removed replicas are absent from selectable replicas and locally fenced. | Publish final view atomically; increment generation and allocate epoch. A matching generation proves final committed membership and descriptor authority. |
| Cleanup / replica file deletion | No routing authority is reintroduced. Cleanup requires durable local fence confirmation and a descriptor/configuration mismatch check. | No epoch unless a client-visible descriptor changes. |

A client does not calculate quorum. A matching request generation proves that the addressed descriptor is the one committed directory view for that phase; it does **not** prove a transition is final unless the descriptor's `raft_configuration_id` and role/state denote `FINAL`. Existing role encoding must be made explicit in the internal/admin contract; if it cannot express `LEARNER`, `DRAINING`, and non-serving status unambiguously, a new internal/admin field is required before implementation.

### 8.3 Allocation, atomicity, and client comparison

The system range persists `next_routing_epoch` and `restore_epoch`. Every directory transaction that changes one or more published descriptors first conditionally reads `next_routing_epoch`, assigns that value to all descriptors in its atomic change set, writes them and an audit record `(epoch, transaction_id, descriptor digests)`, then writes `next_routing_epoch + 1` in the same committed metadata entry. The epoch's durable identity is `(restore_epoch, routing_epoch)`; epoch 0 is reserved and never published.

A retry reuses `transaction_id`, not a guessed number. The metadata operation returns the original committed result if that ID already exists; after an indeterminate response it reads the audit record before attempting a conditional mutation. A failed pre-commit attempt allocates nothing; a committed-but-unacknowledged attempt is discovered and not duplicated.

Clients compare `restore_epoch` first and `routing_epoch` second. Within one restore epoch, larger epochs supersede smaller cached views. A matching descriptor generation may allow an older global epoch only under the existing acceptance rule, but never across restore epochs. Snapshots and metadata restore include both allocator state and audit/idempotency records. A restore creates a new restore epoch and refuses stale prior-epoch routes. At `uint64` exhaustion minus a reserved operational margin, allocator writes fail closed with an administrative `EPOCH_EXHAUSTED` condition; they never wrap.

## 9. Contract effects

| Area | Required future source impact |
| --- | --- |
| Architecture | Update `architecture/02`, `03`, `04`, `06`, and `07` with phase mapping, serving roles, `raft_configuration_id` semantics, reconciliation, and allocator transaction. Keep all wording Proposed until Gate B. |
| API / protobuf | Review `client-v1.proto`, `admin-v1.proto`, and `internal-raft-v1.proto` for explicit configuration phase/serving role, `transition_id`, expected configuration identity, restore epoch in routes, and `EPOCH_EXHAUSTED` reporting. Do not silently overload a field whose current comments cannot distinguish joint/final state. |
| Durable state | Version `ReconfigurationIntent`, configuration observation, allocator counter, epoch audit/idempotency records, local removed-replica fence marker, and snapshot representation. Checksums and atomic recovery are required. |
| Error model | Specify stable stale-route, transition-conflict, unknown-operation, fenced-replica, and epoch-exhaustion reasons and safe refresh/retry guidance in `api/error-model.md`. |
| Compatibility / migration | New fields must be additive and unknown-safe. A mixed-version cluster must retain current conservative behavior until every relevant range and directory writer understands phase roles and restore epoch. Downgrade is blocked once a committed directory record cannot be read by the target binary; document a preflight and rollback point. |
| Recovery / rollback | Reconcile intent to committed range state after metadata or range-leader change. Roll back only uncommitted intent; never roll back committed Raft membership. Operators may pause automation and repair metadata intent, but cannot edit it to elect or restore a voter. |
| Operations / observability | Update add/drain and upgrade/rollback runbooks. Export intent phase/age, reconciliation attempts/conflicts, transition count, configuration mismatch, epoch allocation latency/queue depth, multi-descriptor transaction size, stale-route rate, removed-replica fence status, allocator remaining space, and restore-epoch changes. |

## 10. Invariant trace

| Owning ADR item / invariant | Selected-design location | Affected source documents | P0 evidence |
| --- | --- | --- | --- |
| 0012.1 committed Raft source | 8.1 | ADR 0012; architecture 02, 03, 06 | P0-TR-01, P0-TR-05 |
| 0012.2 configuration-ID meaning | 8.2 | architecture 02, 03; internal/admin API | P0-TR-01 |
| 0012.3 descriptor roles | 8.2 | architecture 02; APIs | P0-TR-02 |
| 0012.4 generation/epoch events | 8.2–8.3 | ADRs 0012/0009; architecture 02 | P0-TR-01, P0-TR-03 |
| 0012.5 matching-generation meaning | 8.2 | client API; error model; architecture 02 | P0-TR-02 |
| 0012.6 removed-replica fence | 8.2; 9 | architecture 03; add/drain runbook | P0-TR-04 |
| 0012.7 reconciliation | 8.1; 9 | architecture 06, 07; upgrade runbook | P0-TR-05 |
| 0012 invariant: one unfinalized voter transition | 8.1 | admin API; architecture 03 | P0-TR-06 |
| 0009.1–2 source/binding | 8.3 | ADR 0009; architecture 02, 06 | P0-TR-03 |
| 0009.3 non-reuse/overflow | 8.3 | durable format; error model; operations | P0-TR-07 |
| 0009.4–5 unknown response/recovery | 8.1, 8.3 | architecture 05, 06; fault plan | P0-TR-05 |
| 0009.6 multi-descriptor commit | 8.3 | architecture 02, 04, 06 | P0-TR-03 |
| 0009.7 client cache | 8.3 | client API; architecture 02 | P0-TR-02 |
| 0009.8 churn observability | 9 | architecture 12; performance methodology | P0-TR-08 |

## 11. P0 verification specification

All scenarios are **planned**. Each run retains binary and schema versions, topology, seed, fault schedule, system/range logs, committed and applied configuration/index traces, directory transaction/audit records, request traces, metrics, snapshot checksums, and oracle output. A passing result requires every assertion across the configured deterministic repetitions; any flake is `quarantined` with owner, expiry, and release restriction.

| ID | Scenario, injection boundary, and topology | Oracle / pass threshold |
| --- | --- | --- |
| P0-TR-01 | Three-voter range; add and remove a voter. Pause before/after learner descriptor, `ConfigJoint`, joint publication, `ConfigFinal`, and final publication. | No descriptor advertises serving authority before its committed phase; every descriptor configuration ID equals a committed range configuration; generation/epoch transitions exactly match the table. |
| P0-TR-02 | Clients retain old descriptors while the range enters joint then final configuration; send reads/writes to old and removed replicas. | A matching generation has only documented phase meaning; removed replicas cannot serve after finalization; stale requests receive safe current route or fence, with no duplicate mutation. |
| P0-TR-03 | Concurrent split/lifecycle and membership directory publications, including an atomic multi-descriptor transaction. Kill metadata leader before and after commit response. | Each committed change set has one shared epoch, no partial descriptor view, no reused epoch, and unknown response resolves to exactly one audit record/result. |
| P0-TR-04 | Finalize removal, partition the removed replica, restart it with old disk, then attempt service/forwarding and cleanup. | Local durable fence plus descriptor/config mismatch blocks service; no request is accepted from old authority after final publication. |
| P0-TR-05 | Kill/re-elect metadata and range leaders at every intent transition; restart from metadata and range snapshots; inject unknown admin responses. | Reconciliation reaches the already committed configuration or an explicit conflict without appending an unrelated membership change or allocating duplicate epoch. |
| P0-TR-06 | Race two administrative voter-set changes for one range, including retries. | Exactly one unfinalized voter-set transition exists; second operation queues/rejects deterministically and cannot overwrite expected configuration. |
| P0-TR-07 | Restore metadata into a new restore epoch; replay stale routes; simulate counter near exhaustion. | Old restore-epoch routes fail closed; allocator state/audits recover; threshold produces controlled exhaustion and never wraps. |
| P0-TR-08 | Sustained reference-topology control-plane churn with concurrent client cache traffic. | Retained metrics identify allocation latency, queue depth, stale-route churn, reconciliation age, and transaction size; performance result is recorded against methodology, not an invented universal threshold. |

## 12. Implementation plan

1. Assign implementation and evidence owners; the Gate-A selection is complete and does not change either ADR status.
2. Define versioned internal records and APIs for intent, phase roles, configuration identity, transition ID, restore epoch, allocator counter, audit entries, and local fences.
3. Implement conditional single-transition admission and the reconciler that reads committed range truth before mutating metadata.
4. Implement one atomic system-range transaction for descriptor set, epoch allocation, audit/idempotency record, and allocator successor.
5. Implement request-side restore-epoch and phase-aware validation, removed-replica durable fencing, and safe stale-route responses.
6. Add deterministic P0 harnesses and retained-artifact collection; update the listed architecture/API/runbook/testing sources as implemented.
7. Obtain an independent Gate-B evidence assessment. Only then may a separate approval review consider changing ADR 0012/0009 and their index rows from Proposed.

## 13. Evidence ledger

| Evidence ID | State | Artifact location | Environment / execution date | Result | Owner / reviewer |
| --- | --- | --- | --- | --- | --- |
| P0-TR-01 | `planned` | To be assigned in deterministic transition harness | Not executed | No result | Owner pending / reviewer pending |
| P0-TR-02 | `planned` | To be assigned in client-route conformance harness | Not executed | No result | Owner pending / reviewer pending |
| P0-TR-03 | `planned` | To be assigned in metadata transaction fault harness | Not executed | No result | Owner pending / reviewer pending |
| P0-TR-04 | `planned` | To be assigned in replica fence fault harness | Not executed | No result | Owner pending / reviewer pending |
| P0-TR-05 | `planned` | To be assigned in recovery fault harness | Not executed | No result | Owner pending / reviewer pending |
| P0-TR-06 | `planned` | To be assigned in admin concurrency harness | Not executed | No result | Owner pending / reviewer pending |
| P0-TR-07 | `planned` | To be assigned in restore/overflow harness | Not executed | No result | Owner pending / reviewer pending |
| P0-TR-08 | `planned` | To be assigned under performance methodology | Not executed | No result | Owner pending / reviewer pending |

Gate B is ineligible until every required P0 row is `passing`, or an independent review approves a genuinely `not-applicable` rationale. `implemented`, `planned`, and `quarantined` do not satisfy Gate B.

## 14. Disposition

**Gate-A decision complete — candidate B approved.** Do not accept the design as implemented, enable membership automation, claim the metadata directory complete, or modify either ADR's **Proposed** status or release block on the basis of this package. Only independent Gate-B evidence and explicit approval may produce `Accept ADR`.
