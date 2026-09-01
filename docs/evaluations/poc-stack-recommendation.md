# POC implementation-stack recommendation

> **Decision: use Kotlin/JVM with Apache Ratis as Stoneforge's first distributed POC path.** This is a scoped implementation-order decision optimized primarily for architectural fit, not raw velocity: Ratis's modular, bring-your-own-transport/log/state-machine design forces Stoneforge to own every integration seam from the start, which matches the narrow-`ConsensusAdapter`, no-leaked-library-types requirement repeated throughout this project's design documents more directly than a more integrated framework does — even though it costs more initial POC scaffolding than the alternative. It is not a production stack approval, benchmark result, stable dependency contract, or evidence that Ratis satisfies Stoneforge's correctness gates.

- **Decision date:** 2026-09-01 (revised)
- **Optimization goal:** the composition most likely to produce, on the first try, the isolated adapter boundary Stoneforge's architecture actually requires — not merely the fastest three-node demo
- **Governing boundary:** [ADR 0003](../adr/0003-raft-library-selection.md)
- **Supporting assessments:** [Language comparison](implementation-language-comparison.md), [Kotlin/JVM ecosystem](kotlin-jvm-implementation-ecosystem.md), [Raft-library evaluation](0003-raft-library-evaluation.md), and [persistence integration](rocksdb-and-raft-persistence-integration.md)

## Revision note

The first version of this document selected SOFAJRaft first, ranking Apache Ratis as its fallback, on a pure minimum-boilerplate/velocity basis. On review, the project owner concluded Ratis makes more sense as the primary candidate. The reasoning: SOFAJRaft's upstream project documents its own RPC layer and storage assumptions, which is convenient but is exactly the kind of framework opinion that can quietly leak into an adapter boundary if it isn't actively fought during the POC. Ratis's more modular, interfaces-first design (pluggable transport, log, and state-machine) does not offer that convenience — it requires Stoneforge to supply those seams from day one, which produces the isolated, replaceable adapter shape this project's design documents have insisted on since ADR 0001, rather than something that has to be retrofitted later. The extra initial integration work is treated as a reasonable cost for getting the architecture right on the first attempt, not as a reason to prefer the more integrated framework.

SOFAJRaft remains a real, closely-ranked second candidate — its multi-group and lifecycle vocabulary genuinely does match Stoneforge's range model well, and it is not being deprioritized for any safety or maturity concern. It is deprioritized specifically because its convenience is the more likely source of adapter leakage, which is the exact risk this POC exists to catch early.

## Selected POC stack

| Layer | Selected POC component | Scope and rationale |
| --- | --- | --- |
| Language and build | Kotlin JVM 2.3.0, Gradle, JDK 25 | Reuses the current repository and toolchain rather than introducing a second build, runtime, and packaging model. |
| Consensus candidate | Apache Ratis behind a Stoneforge-owned `ConsensusAdapter` | First JVM spike because its modular, pluggable transport/log/state-machine architecture requires Stoneforge to own every integration seam from the start, matching the narrow-adapter boundary the design already requires rather than working around a more integrated framework's built-in assumptions. These are candidate APIs to test, not proven Stoneforge behavior. |
| State-machine storage | Existing RocksJava / `org.rocksdb:rocksdbjni:10.2.1` | Reuses the current binding for application state. It does not select the physical Raft-log backend or freeze a production RocksDB version. |
| RPC and schema | gRPC Java, protobuf Java, and `protoc` | Kotlin can call generated Java APIs directly. This avoids adding gRPC Kotlin solely for POC ergonomics while preserving the existing protobuf design as the transport source. |
| Peer transport | Stoneforge-owned bounded gRPC envelope carrying candidate payloads | Keeps cluster, node, range, protocol, fencing, size, admission, and mTLS checks outside candidate types and serialization. |
| Execution | Bounded Stoneforge-owned proposal, peer, apply, and storage work boundaries, evaluated first against JDK 25 virtual threads under an explicit bounded-admission semaphore | A library thread model does not authorize unbounded queues, one thread per range, blocking transport callbacks, or hidden storage work. Virtual threads are the working hypothesis for the blocking-JNI/RocksDB work class, not an assumed conclusion — a virtual thread per task is not itself a bound, so explicit queue/admission limits remain mandatory regardless. |
| Raft persistence | Candidate-supported disposable POC mechanism isolated from application formats | The exact mechanism is recorded with the experiment and may be deleted with it. It creates no storage compatibility promise and makes no ADR 0013 selection. |

The exact Apache Ratis coordinates, tag or commit, modules, transitive dependencies, and resolved native artifacts will be pinned in the first reproducible spike. This document deliberately does not guess a version before that dependency and JDK 25 review.

## Ranking method

The ranking answers a narrower question than pure speed: **which composition should Stoneforge try first to produce a working three-node POC whose `ConsensusAdapter` boundary is actually clean, while writing the least integration boilerplate that isn't otherwise required to get there?** It weighs:

1. how directly the candidate's own architecture forces (rather than merely permits) the narrow-adapter, no-leaked-library-types boundary Stoneforge's design already requires;
2. reuse of the current repository, language, build, JDK, and RocksDB binding;
3. setup required before a three-node replicated state machine can run, and before the adapter-isolation check specifically can be run;
4. apparent fit for one independent Raft group per range and a later multi-group smoke test;
5. extra FFI, native-build, async-runtime, transport, persistence, and lifecycle code;
6. compliance with the current JVM-compatible ADR 0003 boundary; and
7. reversibility through `ConsensusAdapter` and Stoneforge-owned formats.

The ranking does **not** score unmeasured throughput, production reliability, team hiring, long-term maintenance cost, or general language quality. An unknown safety gate cannot be outweighed by POC convenience, and neither can architectural convenience — a library that's merely faster to stand up is not preferred over one whose shape matches the target architecture, when both remain viable candidates under the safety gates.

## Ranked options

### 1. Kotlin/JVM + Apache Ratis + RocksJava + gRPC Java — selected

**Pros**

- Reuses the current Kotlin 2.3.0, Gradle, JDK 25, and `rocksdbjni:10.2.1` baseline.
- Remains inside ADR 0003's accepted JVM-compatible candidate boundary.
- Apache Ratis documents customizable state-machine, transport, log, metrics, and server modules; because none of these come with a built-in opinion, the adapter that results from integrating it is much more likely to already be the isolated, Stoneforge-owned boundary the architecture wants, rather than a wrapper built to work around a more integrated framework's defaults.
- Generated gRPC Java/protobuf Java APIs are directly usable from Kotlin, so the first POC does not need another coroutine-stub layer.
- The candidate can be discarded without changing public APIs or state-machine records if all interaction stays behind `ConsensusAdapter` — and Ratis's pluggable design makes that discipline the path of least resistance rather than something that has to be actively enforced against the library's own assumptions.

**Cons and unknowns**

- Its modularity moves more initial transport, log, state-machine, snapshot, and scheduler decisions into Stoneforge's first spike than a more integrated framework would.
- Exact multi-group scheduling, deterministic timing, persistence callback ordering, learner/joint behavior, and fair shared-resource ownership still require source and runtime proof.
- A built-in local-file log is not automatically compatible with Stoneforge's durability or ADR 0013 boundaries.
- Compatibility with the actual JDK 25, protobuf/gRPC, JNI, and package graph is unproven until a version-pinned build runs.

**Why it wins this ranking:** it is the JVM candidate whose own architecture most directly requires Stoneforge to build the isolated adapter boundary the design already calls for, rather than the candidate that gets to a demo fastest. The extra scaffolding this costs is scaffolding Stoneforge would eventually need to build anyway to keep the library replaceable; starting with a framework that doesn't offer a shortcut around that work means the POC produces the right shape on the first attempt instead of needing a later rebuild to undo a convenient but leaky integration.

### 2. Kotlin/JVM + SOFAJRaft + RocksJava + gRPC Java — close second, not a fallback of last resort

**Pros**

- Reuses the same current repository and remains within ADR 0003.
- SOFAJRaft's upstream documentation directly names multi-group support, learners, snapshots, membership changes, leader transfer, and linearizable reads, reducing the amount of capability scaffolding needed to begin a spike.
- It remains a viable matched candidate for every ADR 0003 conformance experiment, and is a genuinely fast way to reach the crash-ordering and multi-group fairness experiments if velocity turns out to matter more in practice than the architectural-fit case for Ratis.

**Cons and unknowns**

- Framework-owned scheduling, RPC assumptions, queues, storage integration, or serialized state may be difficult to isolate — this is the specific risk that dropped it to second rather than first.
- Upstream features do not prove persistence-before-send, deterministic fault injection, current-term read readiness, snapshot correctness, or hot/cold group fairness.
- A convenient built-in store or transport may reduce POC code while being unsuitable for the production architecture, and the convenience itself makes that substitution easier to miss during a fast spike.

**Switch rule:** move the first POC from Ratis to SOFAJRaft only after recording a concrete Ratis disqualifier against the existing adapter gates (see Stop conditions below) — not merely because Ratis is taking longer to reach a working demo. Slower-but-cleaner is the accepted tradeoff this ranking makes; recovering velocity is not itself a disqualifier.

### 3. Go + etcd Raft + grocksdb + grpc-go — best clean-slate comparison

**Pros**

- etcd Raft exposes a caller-integrated core and an explicit Ready-processing model that is a strong reference for persistence-before-send and deterministic event ownership — architecturally, this is the same "own every seam" shape that makes Ratis the top JVM pick, which is worth naming directly: this is the strongest non-JVM candidate specifically because it shares that property.
- Go's standard testing, race, fuzzing, context, and operational tooling are well suited to distributed-service work.
- grpc-go and protobuf-go provide a direct supported RPC stack.
- CockroachDB — the system this project's own references cite by name for range descriptors, stale-route correction, and control-plane design — uses etcd's Raft library in production. That is the closest real architectural precedent to Stoneforge of anything in this comparison, JVM candidates included.

**Cons and unknowns**

- Requires a new language/runtime decision that supersedes ADR 0003's current JVM-compatible boundary.
- Requires a new Go module/build/package structure and migration or duplication of the existing Kotlin prototype.
- `grocksdb` is a third-party cgo binding, adding native ABI, compiler, C++ runtime, cross-build, lifetime, and packaging work.
- etcd Raft deliberately leaves storage, transport, snapshots, scheduling, and backpressure to the application, increasing POC integration code.

**Disposition:** retain as the leading non-JVM comparative path, not as the current implementation path. If ADR 0003's JVM boundary is ever deliberately reconsidered, this is the candidate that comparison should start from, precisely because of the CockroachDB precedent above — not because of general Go ecosystem maturity.

### 4. Rust + raft-rs + rust-rocksdb + Tonic/Prost — strategic Rust comparison

**Pros**

- raft-rs provides an explicit caller-owned Raft core with strong relevance to multi-Raft architectures, and has direct lineage from TiKV — the system this project's architecture most closely resembles overall (range-partitioned, multi-Raft, RocksDB-backed).
- Rust's ownership model, type system, property testing, fuzzing, and bounded-concurrency tooling can improve local implementation discipline.
- Tonic/Prost and Tokio provide a complete modern RPC/runtime ecosystem.

**Cons and unknowns**

- Requires a superseding language/runtime decision plus a new Cargo workspace and service implementation.
- raft-rs requires Stoneforge to build persistence, transport, snapshots, scheduling, and recovery integration.
- rust-rocksdb introduces C++ compilation, Clang/LLVM, bindgen, linker, feature, libc, and packaging work — a materially larger native-toolchain surface than Go's cgo path for a first spike.
- Blocking RocksDB and snapshot operations require explicit bounded execution outside Tokio workers; the defaults are not a resource-control design.

**Disposition:** retain for a future strategic Rust decision, not for the minimum-boilerplate POC. Technically the closest architectural precedent of any candidate in this comparison (via TiKV), but the native-build risk is the wrong thing to also be learning during a POC whose job is to answer Raft/RocksDB integration questions, not native-toolchain questions.

### Lower-ranked packaged alternatives

- **Go with HashiCorp Raft:** its packaged FSM/store/transport model was built for a single control-plane Raft group (it is what Consul and Nomad use for their own internal coordination), not many independent groups per process. Retrofitting it to Stoneforge's many-group model works against the library's own design, not merely against unproven capability. It also adds the same Go rewrite and cgo RocksDB work as the etcd Raft path without that path's stronger architectural precedent.
- **Rust with OpenRaft:** offers higher-level async storage and network traits, but its own upgrade guide states that pre-1.0 releases are not API- or data-format-stable. That is a concrete, checkable disqualifier for anything beyond a disposable spike, not a general risk-flavor concern.

## Minimum useful POC

The first POC should prove dangerous integration boundaries without attempting the full product:

1. run three local JVM processes;
2. host one range and one Raft group initially;
3. support byte-oriented `Put`, `Get`, and `Delete` operations;
4. permit writes only through the leader and return an explicit not-leader/redirect outcome elsewhere;
5. apply committed mutations to RocksDB and persist applied progress atomically with application state;
6. isolate every candidate call and callback behind `ConsensusAdapter`, and specifically verify this within the first one to two days of the spike — before deeper integration work makes a leaky boundary expensive to unwind;
7. carry peer messages through a bounded Stoneforge-owned envelope or prove why a temporary candidate transport is needed for the earliest adapter-only step;
8. bound proposal, outbound-peer, apply, and storage queues and expose rejection/queue metrics;
9. stop and restart processes around append, hard-state, apply, and client-acknowledgement boundaries; and
10. after one group works, run a small hot/cold multi-group scheduling smoke test before expanding product scope.

The gRPC/protobuf boundary may follow the earliest adapter-only three-node demonstration, but it remains part of the POC exit criteria. A candidate's easiest test transport may be used only inside an isolated preliminary harness and must not become the internal API contract.

## Explicitly deferred

The POC does not need to complete:

- automatic range splitting, merging, placement, repair, or rebalancing;
- the production learner/joint/final orchestration workflow;
- production bootstrap, enrollment, authorization, backup, or resource profiles;
- optimized snapshot transfer or long-retention backup;
- embedded public APIs;
- mixed-version upgrade, rollback, or a supported platform matrix;
- stable protobuf, library wire, state-machine, snapshot, or on-disk compatibility promises;
- a production benchmark or service objective; or
- a physical Raft-log backend, shared/separate RocksDB layout, dedicated append engine, queue policy, or device-isolation decision.

## Non-negotiable boundaries

- `ConsensusAdapter` owns the candidate boundary. Ratis types must not appear in public APIs, replicated commands, range descriptors, application state, snapshot manifests, or Stoneforge peer headers.
- The POC may retain isolated library protocol or persistence bytes only as disposable candidate state with recorded identity and no compatibility promise.
- Candidate convenience cannot weaken hard-state/log persistence ordering, quorum commitment, durable local apply, leader-read readiness, membership safety, or recovery invariants.
- mTLS, cluster identity, restore epoch, node/range assignment, protocol floors, fencing, message limits, and authorization remain Stoneforge checks above a transport library.
- Queues, bytes, blocking operations, workers, snapshots, and per-range work must be bounded and observable.
- [ADR 0013](../adr/0013-raft-log-backend-and-io-isolation.md) remains authoritative: this selection chooses no production Raft-log backend or physical I/O layout.

## Stop conditions

Stop the Ratis POC and record the failed gate before considering SOFAJRaft if the pinned candidate cannot:

1. build and run reproducibly on the selected JDK 25 development/CI target;
2. remain isolated behind `ConsensusAdapter` without leaking its object or format model;
3. expose enough persistence lifecycle to prove persistence-before-send and crash-safe acknowledgements;
4. support deterministic or equivalently reproducible message, timing, restart, and storage-fault tests;
5. preserve application state and applied-position agreement after injected termination;
6. provide a credible bounded many-group scheduling model with cold-group control progress;
7. support the required safe-read and membership paths without bypassing Stoneforge state-machine authority; or
8. accept a bounded authenticated Stoneforge peer boundary without hidden unbounded work or an incompatible transport contract.

A failed gate is evidence against that candidate configuration, not permission to remove the gate. Note that gate 2 is the one this revision specifically expects Ratis to pass more easily than SOFAJRaft would have; a failure there would be the most informative possible outcome and should be recorded in detail even if the POC otherwise proceeds.

## Evidence handoff and production decision

The POC records exact source and dependency versions, dependency graph/SBOM, JDK/native environment, configuration, thread and queue ownership, data directories, fault schedule, event trace, logs, metrics, and recovery outcome. Results feed the conformance experiments in the [ADR 0003 Raft-library evaluation](0003-raft-library-evaluation.md).

This selection becomes neither a production language decision nor a production Ratis approval by successful demonstration alone. A production choice still requires reviewed evidence for persistence ordering, restart, snapshots, membership, elections, read readiness, multi-Raft fairness, transport control, maintenance, compatibility, and operations. Physical persistence decisions continue through ADR 0013 and `LOG-01`–`LOG-07`.

## Source basis

Primary implementation-ecosystem sources were accessed 2026-09-01 and are catalogued in [Technical references](../references.md). The ranking relies on the existing repository baseline plus upstream project documentation for [Apache Ratis](https://ratis.apache.org/), [SOFAJRaft](https://github.com/sofastack/sofa-jraft), [etcd Raft](https://github.com/etcd-io/raft), [grocksdb](https://github.com/linxGnu/grocksdb), [raft-rs](https://github.com/tikv/raft-rs), [rust-rocksdb](https://github.com/rust-rocksdb/rust-rocksdb), [gRPC Java](https://grpc.io/docs/languages/java/basics/), and the language-specific evaluations. Upstream descriptions establish candidate shape only; they do not establish Stoneforge correctness.
