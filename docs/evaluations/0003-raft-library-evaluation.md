# ADR 0003 Raft-library evaluation

> **Status: source assessment and experiment plan with a selected first POC candidate.** Apache Ratis is first in the POC implementation order, selected for architectural fit with the required narrow-adapter boundary; no Raft library or version has passed the production conformance gates. Feature availability is not Stoneforge correctness evidence.

- **Owning decision:** [ADR 0003](../adr/0003-raft-library-selection.md)
- **Assessment date:** 2026-09-01
- **Related evaluations:** [POC stack recommendation](poc-stack-recommendation.md), [Language comparison](implementation-language-comparison.md), [Persistence integration](rocksdb-and-raft-persistence-integration.md)

## Scope fence

ADR 0003 is Accepted as the **selection process and adapter boundary**, not as a production library choice. It currently requires a maintained **JVM-compatible** Raft library. Apache Ratis and SOFAJRaft are therefore the in-bound candidates in this assessment. The [POC stack recommendation](poc-stack-recommendation.md) selects Apache Ratis as the first disposable candidate to implement — because its modular, pluggable design forces the isolated adapter boundary this gate model requires rather than offering a shortcut around it — and orders SOFAJRaft as a close second candidate; it does not waive any gate or approve a library version. Go and Rust candidates are useful comparative references, but choosing one requires a superseding language/runtime ADR before it can satisfy ADR 0003.

Stoneforge will not write its own Raft algorithm unless every maintained candidate fails a documented requirement and a separate decision accepts the substantial correctness and maintenance burden.

## `ConsensusAdapter` contract

A candidate must fit behind Stoneforge-owned types and expose enough control to:

- submit one range's commands and observe committed entries in order;
- persist hard state and entries before the library treats them as durable or sends dependent messages;
- create and restore snapshots at an application-defined checkpoint boundary;
- transport opaque consensus messages keyed by range/group identity;
- drive deterministic ticks and inspect leadership/current-term readiness;
- support learner, joint, final, removal, and leader-transfer operations without bypassing the replicated state machine;
- exercise PreVote and assess CheckQuorum separately;
- serve safe ReadIndex/quorum-confirmed reads only after current-term safety proof and local apply;
- bound per-group memory, proposal, append, and outbound queues; and
- prevent a hot group from starving another group's heartbeats, votes, appends, or apply work.

Library-owned protocol bytes may be isolated in a consensus namespace, but client API, replicated commands, range descriptors, state-machine encodings, snapshot manifests, peer envelope, error semantics, and durability acknowledgements remain Stoneforge-owned.

## Gate model

A candidate receives no aggregate score. An unknown or failed safety gate remains blocking even if the candidate is mature or operationally convenient.

| Gate | Required proof |
| --- | --- |
| Adapter isolation | No public, state-machine, or durable application format depends on library object types. |
| Persistence ownership | A deterministic harness demonstrates required hard-state/log persistence ordering before sends and acknowledgements. |
| Restart and recovery | Crash injection around every persistence and apply boundary reconstructs one valid committed prefix. |
| Snapshots | Application checkpoint, transfer, verification, installation, compaction, and restart preserve state and retry proof. |
| Membership | Learner, joint, final, removal fencing, and leader transfer map to Stoneforge's selected transition phases. |
| Election safety | Deterministic tests cover PreVote/equivalent, CheckQuorum separately, partitions, rejoin, and term inflation. |
| Read readiness | A new leader does not serve linearizable reads before current-term proof and local apply. |
| Multi-Raft scheduling | Many groups share bounded workers/queues and maintain cold-group progress under hot-group pressure. |
| Transport control | Stoneforge can use authenticated bounded gRPC envelopes and a separate snapshot path without exposing library wire contracts. |
| Testability | Clocks, ticks, messages, persistence outcomes, snapshots, and process restarts are controllable and observable. |
| Maintenance | License, governance, releases, security response, supported runtime/platforms, and dependency footprint are acceptable. |

## Candidate map

### JVM-compatible candidates in ADR 0003 scope

| Candidate | Source-level fit | Unknowns requiring a spike | Current disposition |
| --- | --- | --- | --- |
| [Apache Ratis](https://github.com/apache/ratis) | Apache-hosted Java Raft implementation with separate server, transport, log, state-machine, metrics, and gRPC-related modules. Its configurable architecture merits an adapter study. | Persistence callback ordering, deterministic clock/message injection, exact PreVote/CheckQuorum and read-readiness behavior, learner/joint mapping, multi-group fairness, snapshot ownership, and durable-format isolation. | `selected first POC candidate; production evidence pending` |
| [SOFAJRaft](https://github.com/sofastack/sofa-jraft) | Java Raft implementation with a multi-Raft orientation and APIs for ReadIndex, snapshots, membership, and storage integration documented by the project. | Same safety gates as Ratis, plus framework threading/queue ownership, embedded RPC assumptions, RocksDB/log coupling, format compatibility, and whether Stoneforge can own its peer envelope fully. | `close second POC candidate; production spike still required` |

### Comparative candidates outside ADR 0003's current scope

| Candidate | Comparative value | Boundary / unknowns | Current disposition |
| --- | --- | --- | --- |
| [etcd Raft](https://github.com/etcd-io/raft) | Deterministic caller-integrated core whose Ready-processing contract is a useful reference for explicit persistence-before-send integration and multi-group scheduling. | Go implementation; cannot be selected under ADR 0003 as written. Stoneforge must still prove storage, snapshots, scheduling, transport, and durability integration. | `blocked by ADR boundary` |
| [HashiCorp Raft](https://github.com/hashicorp/raft) | Mature higher-level Go implementation with log/stable stores, transport, snapshots, membership, and FSM integration. Useful for comparing framework-owned versus caller-owned control. | Go implementation; cannot be selected under ADR 0003. Packaged ownership may conflict with exact multi-Raft scheduling, transport, and persistence boundaries. | `blocked by ADR boundary` |
| [TiKV raft-rs](https://github.com/tikv/raft-rs) | Rust port/core with TiKV lineage and caller-owned storage/transport integration, useful as a multi-Raft architecture reference. | Rust implementation; cannot be selected under ADR 0003. Requires full storage, transport, scheduling, and native build integration. | `blocked by ADR boundary` |
| [OpenRaft](https://github.com/databendlabs/openraft) | Async application-facing Rust API, documented storage/network traits, examples, and production checklist provide a contrasting integration model. | Rust and pre-1.0 compatibility surface; cannot be selected under ADR 0003. API and durable-format migration risks require version-specific review. | `blocked by ADR boundary` |

Archived or unmaintained libraries are not candidates merely because their API is convenient. For example, the original Java [Atomix](https://github.com/atomix/atomix) repository identifies that implementation as archived, and [Copycat](https://github.com/atomix/copycat) is archived/read-only. Reconsideration would require an independently maintained fork with a credible security and compatibility policy.

## POC implementation order

1. **Apache Ratis first:** its modular, pluggable transport/log/state-machine architecture requires Stoneforge to own every integration seam from the start, which is the isolated adapter shape this gate model requires. This is an architectural-fit judgment, not a velocity judgment.
2. **SOFAJRaft close second:** retain it as the matched JVM alternative if the pinned Ratis configuration fails an adapter, durability, deterministic-test, scheduling, transport, compatibility, or maintenance gate, or if velocity turns out to matter more in practice than the isolation argument favoring Ratis.

The first spike still starts by pinning exact coordinates and completing the candidate card below. Switching candidates requires recording the failed Ratis gate; convenience is not a reason to weaken the contract. A preliminary candidate transport or log may be used only as disposable harness scaffolding and does not define the Stoneforge peer protocol or physical Raft-log layout.

## Required candidate card

Before a spike begins, record for each candidate:

| Field | Required value |
| --- | --- |
| Identity | Module coordinates, exact tag/commit, repository, documentation, release date |
| License/governance | Authoritative license, release authority, maintainers, archival status, security policy |
| Runtime/platform | Language/runtime requirements, supported OS/CPU, native dependencies |
| Consensus features | Evidence for ticks, Ready/event loop, PreVote, CheckQuorum, ReadIndex, membership, leader transfer, snapshots |
| Persistence | Hard-state/log APIs, batching, fsync ownership, truncation, recovery, format ownership |
| Scheduling | Group model, workers/event loops, bounded queues, flow control, metrics |
| Transport | Message ownership, serialization, pluggable transport, TLS/mTLS interaction |
| Compatibility | Wire and storage formats, upgrade policy, rollback/mixed-version expectations |
| Testability | Deterministic time/network, storage failure injection, simulation/property support |
| Stoneforge gap | Unsupported/unknown gate, proposed isolation, required experiment, owner/revalidation date |

## Conformance experiments

### 1. Deterministic event-loop harness

Drive ticks manually for three nodes and many groups. Deliver, duplicate, delay, reorder, and drop messages from a deterministic queue. Assert prefix-compatible committed histories, stable leadership behavior, and reproducible traces.

### 2. Persistence-order harness

Instrument the library integration around hard state, new entries, outgoing messages, committed entries, state-machine apply, and client acknowledgement. Kill or fail storage at each boundary. The candidate passes only if recovery preserves every acknowledged effect and never invents an uncommitted effect.

### 3. Read-readiness harness

Elect a leader while delaying current-term persistence, replication, commit, and local apply independently. Linearizable reads must wait or fail until the selected proof is complete. Exercise ReadIndex, leader change, partition, PreVote, and CheckQuorum behavior separately.

### 4. Membership harness

Add a learner, catch it up, enter joint configuration, publish the selected phase, commit final configuration, fence the removed voter, and retry unknown administrative responses. Assert that committed Raft configuration remains quorum authority throughout.

### 5. Snapshot and compaction harness

Create an application checkpoint that includes user state, applied index/term, descriptor/configuration identity, idempotency ledger, policy state, and fences. Interrupt creation, transfer, install, activation, log truncation, and restart. Reject mismatched or corrupt snapshots.

### 6. Multi-group fairness harness

Run enough groups to exercise scheduler and memory behavior. Saturate one group's proposals, appends, fsync, snapshot, and apply path while another needs heartbeats, votes, and current-term progress. Measure bounded queues and cold-group tail behavior without relying on unbounded threads/tasks.

### 7. Wire and packaging harness

Place library messages inside Stoneforge's authenticated peer envelope without making the library serialization a stable protocol. Exercise mixed versions, unknown fields/features, mTLS identity rejection, message limits, and recovery with the exact packaged runtime/native dependencies.

## ADR 0013 handoff

A Raft library may require or offer a log store, but that fact does not choose Stoneforge's physical Raft-log backend. Candidate-specific persistence APIs become inputs to [RocksDB and Raft persistence integration](rocksdb-and-raft-persistence-integration.md) and the `LOG-01`–`LOG-07` program. No source review or adapter spike by itself removes ADR 0013's release block.

## Source ledger

All sources accessed 2026-09-01.

| Source | Claim supported | Limitation |
| --- | --- | --- |
| [ADR 0003](../adr/0003-raft-library-selection.md) | Adapter requirements, JVM-compatible boundary, and evaluation gates | Stoneforge design, not candidate evidence |
| [Apache Ratis repository](https://github.com/apache/ratis) and [project documentation](https://github.com/apache/ratis/blob/master/ratis-docs/src/site/markdown/index.md) | Project identity, modules, documented architecture and features | Requires exact-version and behavioral verification |
| [SOFAJRaft repository](https://github.com/sofastack/sofa-jraft) and [releases](https://github.com/sofastack/sofa-jraft/releases) | Project identity, release history, documented APIs/features | Upstream claims do not prove Stoneforge gates |
| [etcd Raft README](https://github.com/etcd-io/raft/blob/main/README.md) and [integration contract](https://github.com/etcd-io/raft/blob/main/doc.go) | Caller-owned deterministic core and Ready-processing model | Go/out of current ADR scope; integration still unproven |
| [HashiCorp Raft repository](https://github.com/hashicorp/raft) | Public API, stores, transport, snapshot and membership model | Go/out of current ADR scope |
| [raft-rs repository](https://github.com/tikv/raft-rs) | Rust Raft core and TiKV lineage | Rust/out of current ADR scope |
| [OpenRaft repository](https://github.com/databendlabs/openraft) and [API docs](https://docs.rs/openraft/latest/openraft/) | Rust async traits, documentation, version status | Rust/out of scope; version-specific stability must be audited |
| [Atomix](https://github.com/atomix/atomix) and [Copycat](https://github.com/atomix/copycat) | Archival status | Reassess only if governance changes |

## Disposition

Apache Ratis is selected as the first POC candidate, with SOFAJRaft retained as a close second JVM candidate rather than a fallback of last resort. No candidate has passed the conformance experiments, and no Raft library or version is approved for a production implementation or compatibility commitment. The first implementation work constructs the adapter/harness around a pinned Ratis configuration and treats every unknown gate as blocking evidence. Go and Rust candidates remain comparative inputs to a possible superseding language decision, not shortcuts around ADR 0003.
