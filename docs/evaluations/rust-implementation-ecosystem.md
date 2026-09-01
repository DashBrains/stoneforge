# Rust implementation ecosystem evaluation

> **Status: Open.** This is a planned, source-backed evaluation; it is not a dependency approval, implementation claim, benchmark result, or selection.
>
> **Evaluation state:** `planned`.
>
> **Source access date:** 2026-09-01. Links are primary project documentation, repositories, registries, or protocol documentation. Exact versions, feature sets, native artifacts, and toolchains must be recorded again when an experiment begins.

## Scope and decision boundary

This document evaluates a possible Rust implementation ecosystem for Stoneforge's intended multi-Raft, RocksDB-backed service. It addresses whether the ecosystem can be tested against the existing architecture, not whether it should be adopted. The current repository remains a Kotlin/JVM prototype; no Rust server, dependency graph, public API, persistent format, Raft library, or physical Raft-log backend is selected by this document.

Three decisions remain independent:

1. a Rust language/runtime choice;
2. a Raft library behind the `ConsensusAdapter` required by [ADR 0003](../adr/0003-raft-library-selection.md); and
3. a physical Raft-log backend and I/O layout, which [ADR 0013](../adr/0013-raft-log-backend-and-io-isolation.md) keeps **Proposed** and deliberately unselected.

RocksDB remains the accepted local state-machine engine under [ADR 0004](../adr/0004-rocksdb-layout-and-durability.md). That does not make a Rust binding, native RocksDB build, log layout, or durability mode **Current**. ADR 0003 currently requires a JVM-compatible Raft library, so Rust is comparative whole-project research only; selecting it would first require a superseding language/runtime decision rather than treating a Rust Raft crate as an in-bound ADR 0003 candidate.

## Candidate map

| Area | Candidate / integration | Relevant evidence | Evaluation concern |
| --- | --- | --- | --- |
| Consensus | [`raft-rs`](https://github.com/tikv/raft-rs) (`raft`) | A core Raft module; applications supply storage, state machine, and transport. It supports its default `rust-protobuf` codec and a Prost codec feature. | Explicit integration surfaces may suit a narrow adapter, but Stoneforge must supply all lifecycle, persistence, snapshot, and network behavior. |
| Consensus | [`OpenRaft`](https://github.com/databendlabs/openraft) | Runtime-independent `AsyncRuntime`, pluggable log/state-machine storage and network traits, and documented upgrade guidance. | Broad generic integration surface and evolving API/format rules need a version-pinned adapter spike. |
| Local storage | [`rust-rocksdb`](https://docs.rs/crate/rust-rocksdb/latest/source/README.md) | Rust binding to bundled or externally linked native RocksDB. | C++/bindgen toolchain, ABI/provenance, feature, packaging, and platform behavior are first-order risks. |
| RPC and schema | [`tonic`](https://docs.rs/tonic/latest/tonic/) with [`prost`](https://docs.rs/prost/latest/prost/) | Async HTTP/2 gRPC and Rust Protocol Buffers implementation/code generation. | Generated API compatibility, explicit message limits, deadlines, cancellation, TLS identity, and flow-control behavior must be demonstrated. |
| Runtime | [`Tokio`](https://tokio.rs/tokio/topics/bridging) | Async runtime with blocking-work integration. | RocksDB and file work must not occupy async workers or permit unbounded blocking queues. |
| TLS | [`rustls`](https://docs.rs/rustls/latest/rustls/) and Tonic Rustls transport | Rustls supports TLS 1.2 and TLS 1.3; Tonic provides Rustls transport features. | mTLS chain, expected peer service identity, CA rotation, and fail-closed behavior are application integration responsibilities. |
| Diagnostics | [`tracing`](https://docs.rs/tracing/latest/tracing/) plus [`opentelemetry`](https://docs.rs/opentelemetry/latest/opentelemetry/) | Structured spans/events and an OpenTelemetry API for traces, metrics, context, and propagation. | Cardinality, exporters, propagation, redaction, and durable-operation correlation need Stoneforge conventions. |
| Verification | [`proptest`](https://docs.rs/proptest/latest/proptest/) and [`loom`](https://docs.rs/loom/latest/loom/) | Generated/shrunk property tests and modeled concurrent execution exploration. | Useful complements to, not replacements for, deterministic multi-node and process-crash fault tests. |

The rows describe available integration paths, not equivalent capabilities or an endorsement.

## Consensus candidates and architecture fit

### `tikv/raft-rs`

The [`raft-rs` README](https://github.com/tikv/raft-rs/blob/master/README.md) describes a Rust Raft core for which the user provides log storage, state machine, and transport. That division maps naturally to the required Stoneforge `ConsensusAdapter`: adapter-owned code can drive ticks, pass opaque messages, make persistence ordering visible, and keep library-owned state separate from public and state-machine formats. The repository identifies Apache-2.0 licensing in its [`LICENSE`](https://github.com/tikv/raft-rs/blob/master/LICENSE), publishes the [`raft` crate](https://crates.io/crates/raft), and maintains a [`CHANGELOG`](https://github.com/tikv/raft-rs/blob/master/CHANGELOG.md).

The same low-level boundary is a cost. Stoneforge would have to implement and test the persistence acknowledgement protocol, log/snapshot storage, message dispatch/backpressure, scheduling, and recovery integration rather than inherit a complete service framework. Prost support is feature-selected rather than implicit; the experiment must compile the intended feature combination and ensure no library protobuf bytes become a Stoneforge API or state-machine format. Repository activity, CI, issue count, or downstream use are maintenance signals only; the required assessment is a pinned release's issue response, release cadence, security process, compatibility policy, and transitive dependency provenance.

### OpenRaft

OpenRaft documents pluggable [`RaftLogStorage`, `RaftStateMachine`, and network integration](https://github.com/databendlabs/openraft/blob/main/openraft/src/docs/getting_started/getting-started.md), an `AsyncRuntime` abstraction, and application-defined types through [`RaftTypeConfig`](https://docs.rs/openraft/latest/openraft/trait.RaftTypeConfig.html). Those seams can fit a Rust range replica that owns its state-machine encoding, transport envelope, snapshots, and Tokio scheduling. Its repository declares dual [`MIT OR Apache-2.0`](https://github.com/databendlabs/openraft/blob/main/LICENSE-MIT) licensing and publishes [release notes and compatibility material](https://github.com/databendlabs/openraft/tree/main/openraft/src/docs/upgrade_guide).

OpenRaft's own [upgrade policy](https://github.com/databendlabs/openraft/blob/main/openraft/src/docs/upgrade_guide/upgrade_guide.md) says versions before 1.0 are not stable and classifies changes including data-format and breaking changes. Its README currently describes an alpha 0.10 line alongside maintained 0.9 releases. Therefore neither a pre-1.0 API nor library-owned serialized state may become an unversioned Stoneforge contract. A spike must pin one release and feature set, inspect the durable data it writes, exercise supported upgrade/rollback paths, and establish whether a future adapter migration can read or explicitly reject prior library state.

### Candidate-neutral gates and disqualifiers

Either candidate is disqualified for the proposed implementation if the pinned version cannot demonstrate all of the following through the Stoneforge adapter and harness:

- deterministic ticking, controllable message loss/duplication/reordering/partition, restart behavior, and bounded multi-group scheduling;
- explicit durable ordering for hard state, entries, commit advancement, application, snapshots, compaction, and the acknowledgement point;
- safe current-term leader read readiness plus ReadIndex or a demonstrably equivalent proof; PreVote or documented equivalent; and separately testable CheckQuorum behavior, as required by ADR 0003;
- learner, joint, final, removal, and leader-transfer behavior compatible with the proposed membership protocol;
- opaque range/group-addressed transport messages without embedding candidate types in the internal protobuf contract;
- snapshot creation, transfer, validation, installation, truncation, and restart reconciliation at Stoneforge-defined boundaries; and
- a licensing, maintenance, security-response, dependency, and upgrade posture acceptable after a pinned-version review.

Open questions include API availability for the required membership/read paths in a chosen version; candidate-specific durable formats; the exact encoding and compatibility of messages; the ownership of timers, batching, and outbound queues; and whether either candidate exposes sufficient fault hooks without forks. An upstream API's existence is not evidence that the resulting Stoneforge protocol is correct.

## RocksDB binding and native toolchain

`rust-rocksdb` documents that it builds bundled RocksDB by default and that Clang/LLVM are required for its C++ components. Its [build documentation](https://docs.rs/crate/rust-rocksdb/latest/source/README.md) also documents system-library alternatives (`ROCKSDB_USE_PKG_CONFIG`, `ROCKSDB_LIB_DIR`, and `ROCKSDB_INCLUDE_DIR`), C++-standard controls, compression-related native code, and platform-dependent features. The default `bindgen-runtime` feature dynamically loads `libclang`; `bindgen-static` exists for musl-style environments and the two bindgen modes are mutually exclusive ([crate features](https://docs.rs/crate/rust-rocksdb/latest/features)). The binding's rolling MSRV and bundled native version must be treated as experiment inputs, not a stable Stoneforge baseline.

This gives Rust a direct FFI path to RocksDB's write batches, column families, iterators, checkpoints, WAL options, properties, and errors, but it introduces risks outside ordinary Cargo dependency resolution:

- reproducibility can vary with Rust, Clang/LLVM, C/C++ compiler, linker, C++ standard library, `libclang`, system headers, compression libraries, CPU flags, and whether bundled or system RocksDB is linked;
- a dynamically linked system RocksDB creates ABI and runtime-library provenance requirements, while a bundled/static build affects binary size, CVE response, build time, and licensing-notice packaging;
- Cargo feature unification can silently change native capabilities; build scripts and bindgen create platform-specific failures, especially for cross compilation and musl/Alpine targets;
- RocksDB's native format, binding version, options, and comparator identity must be pinned and checked for upgrade, rollback, and recovery-tool compatibility; and
- binding success does not settle whether `raft_log` shares RocksDB/WAL/device resources with state-machine data. ADR 0013 requires candidate-neutral evidence before any physical layout selection.

The storage integration fits the accepted one-node-database/logical-namespace design only if synchronous state-machine application can preserve the documented single `WriteBatch` atomic boundary for data and applied progress. It must also surface write stalls, compaction, WAL errors, checkpoint failures, free space, and corruption so an affected replica fences rather than serves unsupported strong reads. These are integration requirements, not claims about the binding.

## RPC, runtime, and security integration

### Tonic and Prost

Tonic is a Rust gRPC implementation over HTTP/2; its [transport module](https://docs.rs/tonic/latest/tonic/transport/) supplies client/server transport atop Tokio, Hyper, and Tower. Prost provides Protocol Buffers encoding and generated Rust types. Tonic's documentation notes a default 4 MiB incoming decoding limit and an effectively unbounded default encoding limit; both client and peer contracts therefore require explicit Stoneforge byte limits before decode/proposal/response construction, not reliance on defaults.

A candidate implementation can generate code from the existing `.proto` design files, but generated type names, `prost` encoding behavior, service evolution rules, descriptor handling, and compiler versions are not stable Stoneforge wire commitments merely because they compile. The transport spike must cover unary and streaming RPCs, deadline propagation, cancellation, peer `Exchange` queue pressure, snapshot chunk flow control, bounded compression/decompression, version/cluster/restore-epoch checks, and retry behavior that remains subordinate to state-machine idempotency.

### Tokio and bounded blocking storage execution

RocksDB calls, checkpoint/snapshot file work, fsync-related work, compression, and recovery must not run on Tokio async worker threads. [`spawn_blocking`](https://docs.rs/tokio/latest/tokio/task/fn.spawn_blocking.html) executes work on Tokio's blocking pool, but Tokio adds threads up to a configured maximum and queues additional tasks. Started blocking tasks cannot be aborted, and runtime shutdown waits for them (or times out without terminating them). Tokio explicitly advises a semaphore or similar control for CPU-heavy workloads.

Accordingly, the candidate architecture must use bounded admission plus explicit, observable concurrency limits for storage/apply, snapshot, compaction-adjacent maintenance, and CPU-heavy serialization/checksums. A bounded work queue and semaphore must be owned above `spawn_blocking`; cancellation must be cooperative at safe boundaries, and shutdown must stop admission, drain only to the documented boundary, and report outstanding work. One blocking task or OS thread per range is not an acceptable multi-Raft execution model. The final topology of executors, queue quotas, control-message priority, and I/O isolation remains **Open** pending ADR 0013/0016 evidence.

### Rustls and mTLS

Rustls supports TLS 1.2 and TLS 1.3 and its primary API requires certificate verification; its client configuration uses trusted roots and an expected server name ([Rustls documentation](https://docs.rs/rustls/latest/rustls/)). Tonic provides Rustls transport feature choices, but enabling TLS does not itself satisfy Stoneforge's [security and transport](../architecture/09-security-and-transport.md) contract.

The mTLS experiment must prove server and client certificate-chain validation, expected URI/SAN service identity validation, peer-node-ID binding to current metadata, cluster ID and restore-epoch checks, failure on a wrong CA/identity/cluster, explicit trust-store loading, overlap/cutover rotation, and secret-redacted diagnostics. It must also establish how custom client-certificate verification and identity extraction are implemented, audited, tested, and kept fail-closed. No plaintext listener or permissive development verifier may leak into a production profile.

## Observability and verification

`tracing` supplies structured, event-based diagnostics: spans model time-bounded contexts, events record occurrences, and subscribers collect/filter them ([documentation](https://docs.rs/tracing/latest/tracing/)). The `opentelemetry` crate supplies API-level traces, metrics, logs bridges, context, and propagation, while [`opentelemetry_sdk`](https://docs.rs/opentelemetry_sdk/latest/opentelemetry_sdk/) configures providers, aggregation, and exporters. [`tracing-opentelemetry`](https://docs.rs/tracing-opentelemetry/latest/tracing_opentelemetry/) provides a bridge layer.

A Rust implementation should be evaluated for its ability to correlate request ID, range ID, replica ID, Raft term/index, operation lease, transport peer, and redacted failure reason across gRPC, consensus, storage, and background work. These identifiers need bounded-cardinality metrics labels; values, credentials, tokens, and full certificates must not become trace fields. Required operational metrics remain those in the architecture: durable/applied indices and lag, leader/configuration state, queue depth/rejections, blocking-pool and storage work saturation, RocksDB errors/stalls, snapshot age/failure, TLS/auth failures, disk watermarks, and recovery/quarantine reason. Exporter selection, sampling, metric names, retention, and cardinality budgets are **Open**.

[`proptest`](https://docs.rs/proptest/latest/proptest/) provides generated property tests with shrinking; it can generate operation histories, retries, membership transitions, and storage-state inputs that reduce failing cases. The harness must retain seed/replay information, generated operation trace, library/build versions, and failure artifacts even though shrinking is not a substitute for an oracle. [`loom`](https://docs.rs/loom/latest/loom/) explores modeled concurrent executions using Loom synchronization types and deterministic/mocked external behavior. It is appropriate for small scheduler/queue/ownership primitives, but ordinary third-party synchronization and real RocksDB/gRPC I/O are not automatically visible to Loom, and state-space growth limits it.

Neither tool replaces the planned fault program: deterministic adapter tests, real process gRPC/mTLS tests, crash/power-loss-style persistence tests, and randomized RF=3 nemesis campaigns are required by the [fault-injection plan](../testing/fault-injection-plan.md). Fault tests must target every durable acknowledgement and snapshot activation boundary, including partial persistence, log truncation, disk exhaustion/corruption, hot/cold range interference, cancellation, restart, and certificate/identity rejection.

## Packaging, licensing, maintenance, and compatibility risks

A Rust binary can simplify deployment by shipping application code as one executable, but `rust-rocksdb` can still require or embed native C++ artifacts and dependent system libraries. The packaging decision must declare supported OS, CPU architecture, libc, compiler/build image, bundled-versus-system RocksDB, static/dynamic linkage, compression and TLS crypto provider, CA loading model, debug-symbol strategy, SBOM/provenance, license notices, upgrade/rollback, and offline recovery tooling. Reproducible Linux builds must be tested separately from developer macOS/Windows builds; cross-compilation is a native-toolchain experiment, not an assumed benefit.

`raft-rs` is Apache-2.0; OpenRaft is MIT or Apache-2.0 at the user's option; Tonic, Prost, Tokio, Rustls, tracing, OpenTelemetry, proptest, and loom each require a pinned-release license and notice review through their official package metadata. The native RocksDB and compression transitive graph requires the same review. License compatibility alone does not establish maintenance fitness.

Maintenance assessment must record, for each exact version: repository ownership, release date/cadence, support policy, changelog/upgrade guidance, MSRV, active security advisory process, known CVEs, dependency lockfile, transitive native crates, and response to a representative upgrade. OpenRaft's explicit pre-1.0 stability warning is a material API and data-format risk. `raft-rs` and all supporting crates also need release-specific API/format review; a stable-looking crate version does not make library-owned persisted bytes or generated protobuf output a Stoneforge-compatible format. Stoneforge-owned envelopes, manifests, state-machine records, snapshot metadata, and on-disk format versions must remain explicit and independently migratable.

## Planned validation experiments and evidence

| Experiment | Minimum method | Pass evidence / disqualifying observation |
| --- | --- | --- |
| Reproducible native build | Build a minimal `rust-rocksdb` probe in pinned Linux glibc, Linux musl if claimed, and development targets; record compiler, Rust/MSRV, LLVM/Clang, bindgen mode, RocksDB source/version, features, linker, hashes, and SBOM. | Rebuildable artifact and successful open/write/sync/checkpoint/reopen. Any undocumented native dependency, ABI mismatch, or unreproducible build blocks that target. |
| Atomic state-machine recovery | Use the intended binding to inject process termination before/after each write/apply durable boundary, reopen, and compare data with persisted applied index/checksums. | No applied-index/data disagreement, no service from uncommitted state, and preserved forensic artifacts. |
| Candidate adapter conformance | Implement throwaway adapters separately for pinned `raft-rs` and OpenRaft; drive deterministic ticks, opaque message delivery, storage hooks, snapshots, and lifecycle. | Required ADR 0003 behaviors demonstrable without exposing candidate types/formats. Missing or untestable lifecycle/persistence behavior disqualifies the candidate/version. |
| Read and membership safety | Exercise PreVote/equivalent, isolated-follower rejoin, CheckQuorum separately, leader change, current-term no-op/equivalent safe-read proof, ReadIndex, learner/joint/final/removal, and leader transfer. | The explicit fault-plan oracles hold; strong reads do not proceed before readiness. |
| Multi-Raft scheduling and I/O pressure | Run many groups with a hot range creating append, fsync, WAL, compaction, and snapshot pressure while measuring cold-range heartbeat, vote, election-to-readiness, apply, queue depth, and latency. | Bounded queues/concurrency and preserved cold/control progress. No backend, queue policy, or device-layout winner is inferred until ADR 0013's full comparison. |
| Snapshot, truncation, and migration | Create/install interrupted snapshots, compact/truncate logs, restart during every transition, then test candidate/library and Stoneforge-format upgrade/rollback fixtures. | Valid successor manifests, safe recovery, explicit format rejection/migration, and no deletion of only recovery evidence. |
| gRPC/mTLS interoperability | Use generated Tonic/Prost client and peer services with real Rustls mTLS; test deadlines, cancellation, peer stream flow control, message limits, wrong CA/SAN/cluster, rotation, and redacted telemetry. | Fail-closed identity/cluster validation and bounded resource use; no plaintext or permissive-verifier fallback. |
| Blocking-work saturation and shutdown | Saturate storage/snapshot/checksum work above configured limits; cancel queued and started work; shut down during active work. | Semaphore/queue metrics prove limits; async workers remain responsive; started work is cooperatively fenced/drained and shutdown reports incompleteness accurately. |
| Property, Loom, and fault campaigns | Retain proptest seeds/traces; model queue/lease/fencing primitives with Loom; run deterministic and real-process fault campaigns using the existing matrix. | Reproducible failures shrink/preserve evidence; Loom scope is documented; process tests validate real I/O and mTLS rather than mocked behavior. |
| Packaging and operations | Produce pinned release artifacts, verify notices/SBOM/signature/provenance, scan dependencies, then rehearse upgrade, rollback, reopen, and recovery tools on stored fixtures. | Target support and rollback are demonstrated; unsupported combinations fail explicitly rather than degrading format/security behavior. |

Every run must retain the candidate version and commit, Cargo.lock, feature graph, generated protobuf/compiler versions, Rust/native toolchain metadata, topology/configuration, workload, fault schedule and seed, raw latency distributions, logs/traces/metrics, manifests/checksums, and redacted failure disks where applicable. Results remain `planned` until those artifacts exist and are reviewed.

## Non-selection statement

This evaluation does not choose Rust, `raft-rs`, OpenRaft, `rust-rocksdb`, Tonic/Prost, Tokio, Rustls, an observability stack, a testing framework, a package model, a Raft-log backend, a queue policy, or a device layout. It identifies the source review and experiments needed before a later ADR can make any of those decisions.
