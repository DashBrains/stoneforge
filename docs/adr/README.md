# Architecture Decision Records

This directory records durable architectural decisions and the reasoning behind them. ADRs describe intended system behavior rather than implementation status.

## ADR decision status

- **Proposed** — the ADR is not accepted. It may contain a Gate-A-selected design, but implementation, required evidence, compatibility commitments, and release claims remain incomplete until Gate B.
- **Accepted** — the project has committed to the direction after the required implementation and evidence review. Follow-on ADRs may refine it without contradicting its invariant.

This decision status is distinct from the documentation-wide [design and implementation status](../README.md#status-vocabulary). An ADR may explicitly list open choices; those choices are not decisions merely because they appear in an Accepted record.

The current dependency order, decision-package template, evidence states, and status gates for ADRs 0007–0016 are maintained in the [Proposed ADR acceptance program](../reviews/015-proposed-adr-acceptance-program.md). Their completed Gate-A selections are applied to the ADR bodies and assessed in [review 020](../reviews/020-assessment-of-review-019-and-gate-a-application.md). Gate-A completion and this application do not change an ADR status or release impact; the ADR and this index move together only after the selected mechanism has the required reviewed Gate-B evidence.

## Index

| ADR | Status | Decision |
| --- | --- | --- |
| [0001](0001-module-and-deployment-boundaries.md) | Accepted | Separate transport, routing, consensus, storage, and administration concerns; expose public APIs through gRPC. |
| [0002](0002-range-sharding-and-descriptor-epochs.md) | Accepted | Partition each namespace into ranges with independent Raft groups, per-range descriptor generations, and a global routing epoch. |
| [0003](0003-raft-library-selection.md) | Accepted | Select a Raft library behind a narrow adapter after evaluating correctness, lifecycle, and persistence fit. |
| [0004](0004-rocksdb-layout-and-durability.md) | Accepted | Use RocksDB for local persistent state with explicit separation of replicated data and consensus metadata. |
| [0005](0005-read-consistency-contract.md) | Accepted | Make read consistency explicit in the client API rather than implicit in replica selection. |
| [0006](0006-transaction-scope.md) | Accepted | Start with single-range atomicity and define cross-range transactions as a separately committed protocol. |
| [0007](0007-idempotency-retention-and-garbage-collection.md) | Proposed | Use a replicated durable session/sequence ledger with deterministic retained-result, conflict, expiry, GC, recovery, and split behavior. |
| [0008](0008-authorization-resource-boundaries.md) | Proposed | Use metadata-versioned namespace/action/span policy, separate peer capability, and current authorization before retained-result disclosure. |
| [0009](0009-routing-epoch-allocation.md) | Proposed | Allocate restore-aware routing epochs atomically with descriptor publication, audit identity, and a non-wrapping persisted allocator. |
| [0010](0010-backup-coordination-and-sealed-snapshots.md) | Proposed | Use a serialized sealed-cut workflow with immutable range seals and pins; retain the full-duration barrier until Gate B. |
| [0011](0011-production-topology-profiles.md) | Proposed | Support one production profile: RF=3 data and metadata voters across three independently verified zones. |
| [0012](0012-reconfiguration-publication-and-fencing.md) | Proposed | Publish learner, joint, final, and cleanup phases from committed Raft configuration while metadata intent remains orchestration only. |
| [0013](0013-raft-log-backend-and-io-isolation.md) | Proposed | Use a candidate-neutral comparative evaluation methodology; no Raft-log backend or physical I/O layout is selected. |
| [0014](0014-bounded-staleness-time-model.md) | Proposed | Define bounded staleness as local monotonic replication-evidence age with optional conjunctive index lag, never value age. |
| [0015](0015-bootstrap-discovery-and-authentication.md) | Proposed | Root genesis in operator-provided CA/cluster material and a one-time token, then anchor enrollment in metadata-quorum state. |
| [0016](0016-resource-limits-and-admission-contract.md) | Proposed | Use a committed versioned resource-limit profile with bounded enforcement layers and distinct permanent, temporary, and proof-pressure outcomes. |

## Conventions

- New ADRs use the next zero-padded number and a descriptive kebab-case filename.
- Do not rewrite an Accepted decision to hide history. Supersede it with a new ADR when its direction changes.
- API fields and wire formats referenced here are design contracts until an implementation release declares them stable.
- `Release impact` is an optional header for a Proposed ADR whose unresolved decision blocks an implementation milestone, API stabilization, or production claim. It names the blocked claim without implying that the ADR's undecided mechanism is accepted.
