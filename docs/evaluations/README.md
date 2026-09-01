# Technology evaluations

> **Status: evaluation framework with a scoped POC selection.** The [POC stack recommendation](poc-stack-recommendation.md) selects Kotlin/JVM with Apache Ratis as the first disposable implementation path, chosen for architectural fit with the required narrow-adapter boundary rather than pure velocity. These documents do not approve a production stack, benchmark result, stable dependency, stable API, or production-readiness claim.

Stoneforge intends to reuse maintained storage, consensus, RPC, runtime, security, observability, and testing libraries rather than implement foundational infrastructure without a demonstrated gap. The evaluation set compares candidate ecosystems against Stoneforge's architecture and records a POC implementation order without freezing the production language or dependency graph.

## Evaluation status

| Status | Meaning |
| --- | --- |
| `planned` | Scope and candidate list exist, but source review or required experiments are incomplete. |
| `in progress` | Source review or a reproducible experiment is underway. |
| `completed` | The documented research and required artifacts are complete. This does not select a candidate. |
| `superseded` | A later evaluation replaces the document; retain the old record for traceability. |

A completed evaluation may support a new or amended ADR. A scoped evaluation decision may also choose which disposable candidate to implement first, as the POC recommendation does. Production language, dependency, compatibility, and physical-persistence commitments still require their governing decision and evidence process.

## Evaluations

| Document | Scope | Current status |
| --- | --- | --- |
| [POC stack recommendation](poc-stack-recommendation.md) | Ranked language/library compositions and selected Kotlin/JVM + Apache Ratis first POC path | Scoped POC decision |
| [Kotlin/JVM ecosystem](kotlin-jvm-implementation-ecosystem.md) | JVM runtime, RocksDB JNI, Java Raft candidates, gRPC, concurrency, operations, and testing | Source assessment |
| [Go ecosystem](go-implementation-ecosystem.md) | Go runtime, cgo RocksDB bindings, Go Raft candidates, gRPC, operations, and testing | Source assessment |
| [Rust ecosystem](rust-implementation-ecosystem.md) | Rust runtime, RocksDB bindings, Rust Raft candidates, gRPC, operations, and testing | Source assessment |
| [Implementation-language comparison](implementation-language-comparison.md) | Kotlin/JVM, Go, and Rust comparison with the POC-specific language ranking | Decision input |
| [ADR 0003 Raft-library evaluation](0003-raft-library-evaluation.md) | Consensus candidates, JVM spike order, and accepted `ConsensusAdapter` gates | Decision input |
| [RocksDB and Raft persistence integration](rocksdb-and-raft-persistence-integration.md) | Binding and persistence integration surfaces; later ADR 0013 experiments | Decision input |

## Decision boundaries

Three production decisions remain separate from the selected implementation order:

1. **Implementation language and runtime.** This controls build, packaging, concurrency, native integration, diagnostics, and team-operability trade-offs. The [POC recommendation](poc-stack-recommendation.md) selects Kotlin/JVM for the first proof because it reuses the current repository and stays inside [ADR 0003](../adr/0003-raft-library-selection.md). It does not freeze the production runtime. Selecting Go or Rust would still require a superseding language/runtime decision.
2. **Raft library.** ADR 0003 requires a maintained library behind a Stoneforge-owned `ConsensusAdapter`. Apache Ratis is selected only as the first POC candidate, on architectural-fit grounds — its modular, bring-your-own-transport/log/state-machine design forces the isolation boundary the adapter requires rather than offering a convenient shortcut around it; no version has passed the conformance gates or become a production dependency. SOFAJRaft remains a closely-ranked second candidate, not a discarded one. The Go/Rust candidates remain comparative research rather than candidates permitted by ADR 0003 as written.
3. **Physical Raft-log backend and I/O layout.** [ADR 0013](../adr/0013-raft-log-backend-and-io-isolation.md) deliberately leaves this unselected until comparative durability, recovery, compatibility, and hot/cold-interference evidence exists. A selected POC library, its default store, RocksDB as the state-machine engine, or a RocksDB binding cannot settle this decision.

The current Kotlin/JVM prototype and `rocksdbjni` dependency reduce POC setup work; they are not evidence of a distributed or production-ready stack.

## Candidate-neutral gates

Every candidate must be assessed against the same requirements.

### Consensus and durability

- many independent Raft groups without one thread or process per range;
- explicit persistence ordering for hard state, log entries, committed entries, state-machine apply, and durable acknowledgements;
- application-defined snapshot creation, transfer, installation, validation, and recovery boundaries;
- deterministic ticks and controllable message loss, duplication, delay, reordering, partition, and restart;
- PreVote or equivalent disruption resistance, separately evaluated CheckQuorum behavior, current-term leader-read readiness, and ReadIndex support or an equivalent safe integration;
- learner, joint, final, removal, and leader-transfer operations compatible with Stoneforge's selected membership protocol;
- bounded per-range and per-peer queues, control-message priority, cancellation, and fair scheduling.

### Storage

- maintained RocksDB binding with the required write-batch, column-family or logical namespace, snapshot/checkpoint, iterator, WAL/sync, property, and error surfaces;
- explicit native-library version, build flags, compression features, platform support, and packaging model;
- crash-safe atomic apply of user state and replicated applied progress;
- observable compaction, write-stall, WAL, memory, and checkpoint behavior;
- no assumption that the state-machine binding is also the selected physical Raft-log backend.

### RPC, security, and compatibility

- protobuf and gRPC implementations with unary and streaming support, deadlines, cancellation, flow control, bounded messages, interceptors, and generated-code compatibility rules;
- TLS 1.2 or later and mutual TLS with explicit certificate-chain and service-identity validation;
- support for the proposed client, administration, peer-exchange, and snapshot-transfer contracts without exposing library-owned types;
- version pinning, dependency locking, vulnerability response, and clear upgrade/rollback behavior.

### Runtime and operations

- explicit scheduling ownership for consensus, blocking storage, snapshots, RPC callbacks, and background maintenance;
- bounded allocation and admission before expensive decode, JNI/FFI, proposal, or response construction;
- metrics, traces, structured logs, profiling, crash diagnostics, and controlled high-cardinality labels;
- reproducible Linux builds and declared support for development platforms and target CPU/libc combinations;
- acceptable license, maintenance posture, release cadence, security policy, and transitive dependency footprint.

### Testing

- unit, property/model, fuzz, race/concurrency, deterministic simulation, real-process mTLS, and fault-injection support;
- fault hooks around every durable acknowledgement and snapshot activation boundary;
- retained seeds, configurations, binary/library versions, native build metadata, logs, traces, checksums, and failure disks where applicable;
- no performance conclusion from a microbenchmark or best-case throughput result.

## Source and evidence rules

- Safety-sensitive claims cite protocol papers or primary project documentation/repositories.
- Package availability, version, license, and maintenance claims use official repositories, release metadata, security policies, or official registries.
- Record the access date. Pin an exact candidate version only when beginning a reproducible experiment; a moving `main`, `master`, or `latest` reference is not an experiment input.
- An upstream feature claim establishes only that an API exists. Stoneforge-specific correctness must be demonstrated through the adapter and fault harness.
- Benchmark comparisons follow [Performance methodology](../testing/performance-methodology.md) and retain raw artifacts.
- External production use is useful evidence of maturity, but it cannot replace Stoneforge's durability, compatibility, and fault tests.

## Required validation sequence

Before promoting the selected POC path into a production language or core-dependency commitment:

1. build and package a minimal RocksDB durability probe for each target platform;
2. implement a throwaway `ConsensusAdapter` conformance spike without coupling public or state-machine types to the candidate;
3. run restart tests around persistence acknowledgement, apply, snapshot, and truncation boundaries;
4. run multiple groups under hot-range pressure while measuring cold-range heartbeat, election, and apply progress;
5. exercise learner/joint/final membership and current-term read readiness;
6. run real gRPC/mTLS interoperability, cancellation, message-limit, and backpressure tests;
7. verify dependency locking, native-library provenance, vulnerability scanning, upgrade, rollback, and recovery-tool compatibility; and
8. record results in a later evidence package before a selection ADR is approved.

## Selection boundary

The [POC stack recommendation](poc-stack-recommendation.md) chooses Kotlin/JVM with Apache Ratis as the first disposable implementation path, on architectural-fit grounds, and orders SOFAJRaft as a close second candidate rather than a fallback of last resort. The evaluation set does **not** approve a production language/runtime, a production Raft library or version, a stable RocksDB binding/version, a physical Raft-log backend, a queue policy, or a device layout. It defines the evidence needed to turn a fast POC choice into a reviewed long-term decision without reinventing RocksDB, Raft, protobuf, or gRPC.
