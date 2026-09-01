# Implementation-language comparison

> **Status: source assessment with a scoped POC ranking; no empirical results or production language selected.** Kotlin/JVM is the selected first POC language under the [POC stack recommendation](poc-stack-recommendation.md). This document does not authorize a rewrite, production dependency choice, or release claim.

- **Assessment date:** 2026-09-01
- **Authority:** [Technology evaluation framework](README.md)
- **Language assessments:** [Kotlin/JVM](kotlin-jvm-implementation-ecosystem.md), [Go](go-implementation-ecosystem.md), [Rust](rust-implementation-ecosystem.md)

## Decision boundary

[ADR 0003](../adr/0003-raft-library-selection.md) currently directs Stoneforge to select a **JVM-compatible** Raft library behind a `ConsensusAdapter`. Kotlin/JVM is therefore the only in-bound implementation path under that ADR as written. Go and Rust are legitimate whole-project alternatives, but choosing either would require a superseding ADR that deliberately changes the language/runtime and Raft-library boundary before implementation proceeds on that basis.

The current Kotlin project and `rocksdbjni` dependency make Kotlin/JVM the lowest-change prototype path. The [POC recommendation](poc-stack-recommendation.md) now makes that path the selected starting point for a disposable distributed proof. This narrow selection does not establish Kotlin/JVM as the production winner. Conversely, ecosystem maturity or production use cannot by itself authorize Go or Rust against the accepted JVM boundary.

## POC language ranking

This ranking optimizes for **time to a useful POC and minimum new integration boilerplate**, not for unmeasured production performance or general language quality.

| Rank | Language path | POC judgment | Boundary |
| --- | --- | --- | --- |
| 1 | **Kotlin/JVM** | Reuses Gradle, Kotlin 2.3.0, JDK 25, the current source tree, and `rocksdbjni:10.2.1`; it avoids a language rewrite and new FFI binding before consensus work begins. | **Selected for the first POC only.** Production dependency and runtime evidence remain open. |
| 2 | **Go** | Strong distributed-service and deterministic Raft ecosystem, but requires a new project/runtime plus cgo RocksDB integration. | Comparative alternative; requires a superseding language/runtime decision. |
| 3 | **Rust** | Strong explicit-control and safety tooling, but requires a new Cargo/Tokio/Tonic service and a larger native RocksDB build surface. | Comparative alternative; requires a superseding language/runtime decision. |

The composed library ranking and detailed pros, cons, minimum POC, and stop conditions are authoritative in the [POC stack recommendation](poc-stack-recommendation.md).

## Normalized comparison

The table records source-level capabilities and integration risks. `Needs spike` means primary sources do not prove Stoneforge-specific behavior.

| Dimension | Kotlin/JVM | Go | Rust |
| --- | --- | --- | --- |
| Current repository fit | Existing Gradle/Kotlin/JDK project and RocksDB JNI experiment | Requires a new module/build and a superseding language decision | Requires a new Cargo workspace/build and a superseding language decision |
| ADR 0003 boundary | In-bound | Blocked until superseding ADR | Blocked until superseding ADR |
| RocksDB integration | Official RocksJava/JNI artifact; native loading and off-heap accounting remain operational concerns | Third-party cgo binding is required; native ABI, compiler, and cross-build constraints require proof | Maintained Rust binding candidates compile/link native RocksDB; LLVM/Clang/features and build reproducibility require proof |
| Raft candidate shape | Apache Ratis and SOFAJRaft merit adapter evaluation; framework ownership and deterministic hooks need proof | etcd Raft offers a caller-integrated deterministic core; HashiCorp Raft offers a more packaged model; both need Stoneforge adapter tests | raft-rs offers a deterministic core with TiKV lineage; OpenRaft offers a higher-level async surface but has pre-1.0 compatibility risk |
| gRPC/protobuf | Official gRPC Java and protobuf Java; optional Kotlin coroutine stubs | Official grpc-go and protobuf-go | Tonic/prost ecosystem; generated-code and upstream gRPC conformance/version policy need explicit control |
| Scheduling | Coroutines, bounded executors, and virtual threads are available; JVM GC, JNI blocking, and event-loop ownership need isolation | Goroutines/channels/context are operationally direct; cheap tasks still need explicit bounded queues and ownership | Tokio and ownership model support explicit isolation; blocking RocksDB and CPU work need bounded dedicated execution |
| Memory model | Managed heap plus RocksDB native/off-heap memory complicates unified accounting | Managed heap plus cgo/native RocksDB memory; runtime and native accounting remain separate | Strong ownership and memory safety for Rust code, but RocksDB remains native C++ and can fail outside Rust's guarantees |
| Build/package | Mature JVM tooling; native JNI artifacts and container/libc matrix must be tested | Simple Go binaries are complicated by cgo/RocksDB, reducing static-cross-compile advantages | Cargo is reproducible with a lockfile, but native C++/bindgen/linker toolchains increase build surface |
| Runtime diagnostics | JFR, JVM metrics, heap/thread tooling, Micrometer/OpenTelemetry | pprof, runtime metrics, race detector, Prometheus/OpenTelemetry | tracing, metrics, profiling and sanitizers; ecosystem integration is more assembly-oriented |
| Test tooling | JUnit Platform, property libraries, process/container tests, JMH; deterministic Raft hooks are candidate-specific | `go test`, race detector, native fuzzing, deterministic Raft simulation; strong standard tooling | proptest, cargo fuzz, loom for bounded models, process tests; real dependency/disk/network faults remain separate |
| Operational familiarity | Broad JVM operational ecosystem, but GC/native interactions must be tuned and measured | Broad cloud/distributed-system deployment experience and straightforward runtime operations | Strong safety/tooling benefits with higher native and async integration specialization |
| Primary uncertainty | Whether a maintained JVM Raft candidate exposes enough persistence, timing, multi-group, and fairness control | Whether third-party RocksDB binding and cgo lifecycle are acceptable for the production/storage support matrix | Whether Raft/runtime/binding version stability and native build complexity fit the project's delivery and support capacity |

## Reuse opportunities

None of the three paths requires Stoneforge to implement its own RocksDB API, Raft algorithm, protobuf compiler, gRPC stack, TLS implementation, metrics substrate, or basic property/fuzz framework.

| Component | Kotlin/JVM research set | Go research set | Rust research set |
| --- | --- | --- | --- |
| RocksDB | RocksJava / `rocksdbjni` | `linxGnu/grocksdb` | `rust-rocksdb/rust-rocksdb` |
| Raft | Apache Ratis; SOFAJRaft | `etcd-io/raft`; HashiCorp Raft | `tikv/raft-rs`; OpenRaft |
| gRPC/protobuf | gRPC Java, gRPC Kotlin, protobuf Java | grpc-go, protobuf-go | tonic, prost |
| Runtime | Kotlin coroutines, Java executors/virtual threads | Go runtime, contexts, goroutines/channels | Tokio and bounded blocking executors |
| Metrics/tracing | Micrometer, Prometheus/OpenTelemetry exporters | Prometheus client, OpenTelemetry Go | tracing, metrics exporters, OpenTelemetry Rust where maturity permits |
| Tests | JUnit/Kotlin test, property testing, Testcontainers, JMH | standard test/race/fuzz/benchmark tools | proptest, loom, cargo fuzz/bench, process/container tools |

These are candidates, not a dependency manifest. Exact coordinates and versions must be pinned only for a reproducible spike.

## Safety gates that cannot be scored away

A language bundle is not selectable if its proposed integration cannot demonstrate:

1. persistence-before-send and persistence-before-durability-ack ordering;
2. atomic application state and durable applied progress;
3. deterministic consensus timing and fault injection;
4. application-owned snapshot/checkpoint and recovery validation;
5. learner/joint/final membership and current-term read readiness;
6. bounded multi-group scheduling and cold-range progress under hot-range load;
7. bounded gRPC decode, queueing, streaming, and response construction;
8. mTLS identity validation and compatible protobuf evolution;
9. reproducible native RocksDB builds, upgrades, and recovery; and
10. sufficient maintained-library, license, security, and platform support.

## Non-comparable claims

- Upstream benchmark results use different hardware, durability, topology, workloads, and failure assumptions and are not Stoneforge evidence.
- Production adoption does not prove the required adapter semantics or crash boundaries.
- Memory safety in one language does not make native RocksDB, persistence ordering, or distributed protocols safe automatically.
- A convenient Raft framework may reduce integration code while reducing control over durability or multi-Raft scheduling; line count is not a correctness metric.
- A simple runtime deployment does not remove native RocksDB packaging and recovery-tool compatibility work.

## Required comparative spikes

The selected Kotlin/JVM POC runs first. Equivalent disposable spikes remain required before a later production language comparison can treat candidate behavior as evidence:

1. **Native storage probe:** open, write-batch, sync, checkpoint, reopen, detect corruption, report native versions, and package for every target platform.
2. **Raft adapter probe:** three nodes and many groups with explicit Ready/event ownership, deterministic ticks, persisted hard state/log, snapshots, and membership changes.
3. **Crash-boundary campaign:** stop the process before and after each persistence, send, commit, apply, and acknowledgement transition.
4. **Hot/cold scheduling:** pressure one range's proposals, replication, fsync, compaction, and snapshots while measuring another range's control progress.
5. **RPC/security probe:** run client, peer exchange, and snapshot RPCs over mTLS with deadlines, cancellation, bounded messages, and version mismatch.
6. **Compatibility probe:** upgrade and roll back language runtime, Raft candidate, RocksDB binding/native engine, protobuf runtime, and recovery tooling using retained fixtures.
7. **Operations probe:** collect equivalent logs, metrics, traces, profiles, crash diagnostics, dependency inventory, SBOM, and vulnerability results.

All results must follow [Performance methodology](../testing/performance-methodology.md), [Correctness matrix](../testing/correctness-matrix.md), and [Fault injection plan](../testing/fault-injection-plan.md).

## Disposition

Kotlin/JVM is selected as the first POC language because it is structurally compatible with ADR 0003 and reuses the existing prototype, build, JDK, and RocksDB binding. This is not a production language/runtime selection. Go and Rust remain whole-project alternatives requiring a superseding language decision. Any production commitment must follow matched safety, maintenance, compatibility, packaging, and operations evidence rather than this velocity-focused ranking or ecosystem reputation alone.
