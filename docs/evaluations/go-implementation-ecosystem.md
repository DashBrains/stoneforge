# Go implementation ecosystem evaluation

> **Status: Open — evaluation only; not implemented and not a selection.**
>
> This document assesses whether a Go implementation can satisfy the existing Stoneforge design authority. It neither changes the accepted JVM-compatible evaluation boundary in [ADR 0003](../adr/0003-raft-library-selection.md), selects a language, library, storage binding, version, or packaging profile, nor creates an implementation or production-readiness claim. Terms such as **Current**, **Proposed**, **Open**, and **Deferred** have the meanings in the [documentation status vocabulary](../README.md#status-vocabulary).
>
> **Source access date:** 2026-09-01 for every external source cited below. Sources are primary project repositories or official Go, gRPC, Prometheus, and OpenTelemetry documentation.

## Scope and decision frame

Stoneforge requires many independently scheduled Raft groups, a RocksDB-backed crash-atomic state-machine apply boundary, bounded multiplexed peer transport, deterministic fault injection, and the three packaging profiles in [deployment models](../architecture/11-deployment-models.md). Its explicit non-negotiables include the adapter and persistence/tick requirements in [ADR 0003](../adr/0003-raft-library-selection.md), the atomic `applied_index`/user-state boundary in [storage and recovery](../architecture/05-storage-and-recovery.md), and the resource-limit contract in [ADR 0016](../adr/0016-resource-limits-and-admission-contract.md).

The relevant question is therefore not whether Go can run Raft or call RocksDB. It is whether a bounded, observable, testable Go engine can demonstrate those contracts without allowing library defaults, goroutine accumulation, native-resource lifetime, or deployment variation to become hidden correctness mechanisms.

| Area | Evidence needed before any later selection | Initial ecosystem reading | Status |
| --- | --- | --- | --- |
| Consensus | Explicit durable-ack ordering, snapshots, membership, safe reads, deterministic ticks, and bounded replication per group | Both evaluated libraries expose application-owned durability/transport seams, but neither supplies Stoneforge multi-Raft orchestration | **Open** |
| Storage | Exact RocksDB ABI/version, crash-atomic write path, bounded native memory, failure handling, and reproducible builds | `grocksdb` provides a CGO C-API binding, not a storage/recovery proof | **Open** |
| Network/security | gRPC framing limits, deadlines, mTLS identity checks, cancellation, and fair peer scheduling | grpc-go and protobuf-go provide building blocks; Stoneforge policy and scheduling remain application work | **Open** |
| Operations | Metrics, traces, profiling, module/SBOM/vulnerability process, and supported binaries/images | Mature Go ecosystem components exist; support policy and supply-chain evidence remain required | **Open** |
| Verification | Race, fuzz, deterministic simulated time/network/disk, and process-level mTLS tests with Stoneforge oracles | Go tooling helps find classes of defects but cannot establish Raft correctness by itself | **Open** |

## Consensus libraries

### etcd-io/raft

[etcd-io/raft](https://github.com/etcd-io/raft) is Apache-2.0 licensed and describes itself as a stable, feature-complete core Raft library. It deliberately leaves durable storage and network transport to the embedding application. Its `Node` workflow exposes `Ready` batches: the application persists hard state, entries, and snapshots; sends messages only after the required persistence; applies committed entries/configuration; then calls `Advance`. Its documented controls include `MaxSizePerMsg`, `MaxInflightMsgs`, replication flow control, batching, and protection against unbounded log growth after quorum loss. [Repository README and LICENSE](https://github.com/etcd-io/raft)

That ownership model can map to Stoneforge's adapter requirement: persist Raft metadata/log bytes in a Stoneforge-owned backend, atomically apply each committed command using the RocksDB boundary, and transmit opaque messages through the internal `Exchange` transport. It also means the application, rather than the library, must make every ordering edge explicit: no `Ready` acknowledgement before durable persistence; no message whose safety assumes unpersisted predecessor state; no externally visible apply result before the synchronous RocksDB batch succeeds. The library's in-memory `MemoryStorage` is a test/prototype component and is not a restart solution. [etcd-io/raft usage and features](https://github.com/etcd-io/raft#usage)

Its repository includes `rafttest`, test data, TLA material, unit/integration tests, and benchmark coverage, which is useful candidate evidence but not evidence that Stoneforge's adapter is correct. PreVote and CheckQuorum behavior must be verified against the exact pinned version and configuration: Stoneforge requires PreVote or a documented equivalent, while CheckQuorum is separately evaluated for leader readiness, as stated by [ADR 0003](../adr/0003-raft-library-selection.md). Do not infer either property merely from a general “leader loses quorum” feature statement.

**Fit questions.** Can a `RawNode`-style deterministic drive loop run many groups from an explicit tick source without a goroutine per pending event? Can the selected version expose the necessary hard state, snapshot, read-index/readiness, configuration, and outbound-message transitions without custom forks? Can per-group and global byte/message budgets be applied before calling the library and during ready processing? These are validation questions, not a conclusion about suitability.

### HashiCorp Raft

[HashiCorp Raft](https://github.com/hashicorp/raft) is MPL-2.0 licensed. It is a replicated-log library coupled to an application-defined FSM and interfaces for log/stable stores, snapshots, and transports. The repository supplies in-memory and network/TCP transport components, in-memory testing components, file/in-memory/discard snapshot stores, integration tests, and recommends pinning tagged releases. Its snapshot contract requires restoration to yield the same state as replaying the compacted log. [HashiCorp Raft README, API, and LICENSE](https://github.com/hashicorp/raft)

Those interfaces can isolate Stoneforge from a library-owned durable format, but their supplied transports and snapshot/store implementations are not automatically the Stoneforge peer protocol, RocksDB atomic-apply boundary, mTLS identity model, or range-aware scheduling policy. The public repository documentation does not establish a multi-group scheduler, shared fair multiplexed transport, range routing, or cross-group resource isolation. Those must be supplied behind a Stoneforge adapter and validated under the required fault plan.

MPL-2.0 is a file-level copyleft license; compliance review must cover modifications and distribution obligations for the exact dependency and any forks, rather than treating it as interchangeable with Apache-2.0. [MPL 2.0 text](https://www.mozilla.org/en-US/MPL/2.0/FAQ/)

**Fit questions.** Can calls into the library be driven/cancelled and persisted with the required deterministic order? Can a single node host the required number of groups without unbounded goroutines, timers, streams, or snapshot workers? Can membership transitions, leader transfer, PreVote, CheckQuorum/equivalent, and safe linearizable reads be proven with the exact release? The answers are **Open**.

### Shared consensus constraints and disqualifiers

Neither library eliminates the following application obligations:

- One Stoneforge-owned `ConsensusAdapter` per range; no Raft types or serialized library messages in user state or public API.
- Durable hard-state/log/snapshot ordering; range-local, synchronous atomic RocksDB application; replay from `applied_index + 1`; and quarantine on corrupt local state, as required by [storage and recovery](../architecture/05-storage-and-recovery.md).
- A deterministic clock/tick interface, bounded input/output work, and explicit handling for messages delayed by persistence or admission.
- Learner-first, joint-consensus membership; at most one unfinalized voter transition; and no metadata workflow that changes a quorum outside committed Raft entries.
- Current-term leader read readiness plus ReadIndex/quorum confirmation and local application before a `LINEARIZABLE` read, as required by [Raft replication and membership](../architecture/03-raft-replication-and-membership.md).

A candidate is disqualified for Stoneforge's intended distributed release if it cannot demonstrate any of those properties with the pinned release, or requires an unreviewed fork to do so. A library's license, release/tag provenance, unpatched security issue, or inability to isolate library-owned persisted state is likewise a release-blocking issue until resolved; it is not a reason to silently relax the architecture.

## RocksDB through grocksdb and CGO/native risk

[`linxGnu/grocksdb`](https://github.com/linxGnu/grocksdb) is an MIT-licensed Go binding derived from `tecbot/gorocksdb`. Its README describes CGO linking to RocksDB and native dependencies including Snappy, zlib, LZ4, and Zstandard (with optional bzip2), supports multiple RocksDB major versions, and exposes most—not all—of the C API. It explicitly adopts a no-`defer` convention for C memory, leaving callers responsible for timely native-resource release. [grocksdb README and LICENSE](https://github.com/linxGnu/grocksdb)

This makes it a possible interop layer, not a durable-storage selection. The following risks require explicit ownership and test evidence:

| Risk | Why it matters to Stoneforge | Required control/evidence | Status |
| --- | --- | --- | --- |
| ABI/linker mismatch | Go compilation can succeed while the loaded RocksDB/shared C++ runtime differs from the headers/binding expectations | Pin binding commit, RocksDB version/build options, compiler/libstdc++ ABI, compression libraries, OS/architecture; validate at startup and in CI images | **Open** |
| Native lifetime/leaks | Go GC does not bound C++ objects, iterators, slices, write batches, options, or snapshot/checkpoint handles | Centralize ownership with explicit `Close`/destroy paths; track native allocation/FD counts; soak and cancellation tests | **Open** |
| CGO scheduling/blocking | Long native calls and callback behavior can consume OS threads and delay Raft/apply/heartbeat work | Separate bounded I/O/apply execution; measure scheduler/OS-thread pressure under compaction, fsync, snapshots, and disk stalls | **Open** |
| Crash/durability semantics | Binding calls cannot make filesystem/cache/WAL settings prove power-loss behavior | Pin `WriteOptions` and filesystem assumptions; inject process kills around every persistence/apply/snapshot transition; inspect recovered state | **Open** |
| Unsupported/new C APIs | “Almost C API” coverage can prevent required observability, compaction, or recovery controls | Maintain a required-API inventory against the exact RocksDB release; reject or wrap unsupported calls explicitly | **Open** |
| Distribution/security | Native libraries, licenses, CVEs, symbols, and platform packages enlarge the release/SBOM surface | Reproducible artifacts and SBOMs that include Go modules and native packages; signed/provenanced build inputs; vulnerability review for both ecosystems | **Open** |

The binding must not expose raw RocksDB handles to Raft, RPC, or client layers. A narrow Stoneforge storage interface should own write options, `WriteBatch` construction, iterator lifetime, checkpoints, snapshots, error classification, and shutdown. The required semantic proof remains the existing one: user mutation, idempotency record/result, lifecycle change, and `applied_index` are one synchronous write boundary; recovery never serves before replay and validation. [RocksDB atomic flush and checkpoint documentation](https://github.com/facebook/rocksdb/wiki/Atomic-Flush), [Stoneforge storage contract](../architecture/05-storage-and-recovery.md)

## RPC, protobuf, and transport security

[`grpc-go`](https://github.com/grpc/grpc-go) and [`protobuf-go`](https://github.com/protocolbuffers/protobuf-go) are Apache-2.0 licensed Go implementations of gRPC and Protocol Buffers. Generated protobuf types and gRPC service stubs can implement the existing `.proto` design, but `.proto` files remain non-final design artifacts and do not select generated APIs, schema versioning practice, or a transport scheduler. [grpc-go LICENSE](https://github.com/grpc/grpc-go/blob/master/LICENSE), [protobuf-go LICENSE](https://github.com/protocolbuffers/protobuf-go/blob/master/LICENSE), [Stoneforge API status](../README.md)

grpc-go supports unary, client-streaming, server-streaming, and bidirectional RPCs. It permits one concurrent sender and one concurrent receiver on a stream, but not multiple concurrent senders or receivers; `CloseSend` must not race with `SendMsg`. Stream resources are released by reaching a terminal receive error, cancelling the context, or closing the connection. [grpc-go `ClientStream`](https://pkg.go.dev/google.golang.org/grpc#ClientStream) These constraints make a single owner goroutine per stream direction, an explicit outbound queue, and cancellation-aware teardown necessary; concurrent range workers must not write directly to a shared `Exchange` stream.

Each RPC needs a finite deadline inherited or capped at the service boundary. `context.Context` carries deadlines and cancellation and is safe for concurrent use; callers must invoke returned cancellation functions to release associated resources. [Go `context` package](https://pkg.go.dev/context) Context cancellation is cooperative: every enqueue, disk wait, snapshot chunk, retry timer, and stream loop must select on `ctx.Done()` or an equivalent node-shutdown signal. Cancellation alone does not retract a committed command, so request identity/idempotency remains a replicated state-machine concern.

For TLS, grpc-go clients use transport credentials and servers use `grpc.Creds`; its `WithInsecure` option is deprecated. [grpc-go dial and server options](https://pkg.go.dev/google.golang.org/grpc#WithTransportCredentials) Use Go's `crypto/tls` and `x509` validation to require TLS, verify chain and expected service identity, and configure client-certificate verification for mTLS. [Go `crypto/tls` documentation](https://pkg.go.dev/crypto/tls), [Go `crypto/x509` documentation](https://pkg.go.dev/crypto/x509) Stoneforge still must implement cluster ID/restore epoch checks, URI/SAN identity-to-node binding, enrollment/assignment authorization, certificate rotation overlap, fail-closed bootstrap, and audit treatment from [security and transport](../architecture/09-security-and-transport.md). TLS authenticates a peer; it does not authorize a range operation or establish Raft membership.

**Transport bounds required for either library.** Before protobuf decode/allocation, cap frame/envelope and decompressed sizes. Bound per-stream, per-peer, per-range, and node-global queued messages and bytes; enforce a fixed maximum append batch and snapshot chunk; bound active streams, snapshot transfers, retries, and handshake work; reserve capacity or a demonstrably equivalent scheduler for heartbeats/votes/control traffic; and make overload outcomes explicit. Exact numbers remain **Open** until the committed `ResourceLimitProfile` is derived and verified under [ADR 0016](../adr/0016-resource-limits-and-admission-contract.md). grpc-go flow control and contexts do not prove Stoneforge's cross-range fairness or admission contract.

## Goroutines, scheduling, and explicit bounds

A goroutine is lightweight and multiplexed over OS threads, but Go does not turn an unbounded source of work into a bounded system. A buffered channel blocks only when full; creating a goroutine before a bounded send can still accumulate blocked goroutines. The Go language/runtime documentation presents channels and synchronization primitives, while the `runtime` package exposes `GOMAXPROCS`; neither is an application-level fairness, latency, or resource-isolation guarantee. [Go concurrency guidance](https://go.dev/doc/effective_go#concurrency), [Go channel specification](https://go.dev/ref/spec#Channel_types), [Go `runtime` package](https://pkg.go.dev/runtime)

The implementation must define and measure explicit bounds rather than relying on scheduler behavior:

| Work class | Required bounded design |
| --- | --- |
| Raft ticking and state transitions | Central or sharded deterministic tick driver; bounded ready-work per pass; no timer/goroutine per delayed message without a cap and cancellation path |
| Proposal/apply | Bounded per-range proposal bytes/items and node-global work queue; fixed/constrained worker budget; serialized per-range apply; admission before Raft proposal |
| Peer transport | One controlled stream owner per direction; bounded per-range and global queues; fair dequeue; control-path reserve/priority; bounded reconnect/backoff attempts |
| Snapshot/repair | Bounded concurrent transfers, chunk bytes, buffering, disk staging, hashing/compression CPU, and retries; independent but shared node budgets |
| RocksDB/native I/O | Bounded calls/workers and isolation from timer/transport progress; observable queue wait, operating-system thread count, native allocations, FDs, and disk stalls |
| Request lifecycle | Every spawned operation is registered to a node/range lifecycle, observes deadline/cancellation, has a `WaitGroup`/join path, and is drained or fenced at shutdown |

These are structural requirements; this evaluation supplies no numeric defaults. The exact caps must include worst-case protobuf/framing, command, log/WAL, native-copy, response, and snapshot amplification and must use the same pressure categories as ADR 0016. A blocked callback, exhausted worker pool, queue cap, or cancellation must result in a defined observable refusal/degraded state, not an election storm, silent data loss, or unlimited goroutine growth. This directly supports the existing embedded-host executor/budget requirements in [deployment models](../architecture/11-deployment-models.md).

## Observability

[`client_golang`](https://github.com/prometheus/client_golang) is Apache-2.0 licensed and implements Prometheus metric types, registries, and HTTP exposition. [client_golang README and LICENSE](https://github.com/prometheus/client_golang) The [OpenTelemetry-Go](https://github.com/open-telemetry/opentelemetry-go) API/SDK is Apache-2.0 licensed and provides tracing and metrics APIs/SDKs. [OpenTelemetry-Go README and LICENSE](https://github.com/open-telemetry/opentelemetry-go)

These are instrumentation libraries, not a telemetry contract. Instrumentation must avoid unbounded label cardinality: `range_id`, key, principal, request ID, peer address, certificate subject, and error text must not become unbounded metric labels. Keep detailed identifiers in sampled/redacted logs or traces subject to retention controls, and use bounded-cardinality classifications for metrics.

Minimum candidate evidence is that the shared engine emits, without data/secret leakage: per-range role/term/configuration; committed, durable, and applied indices; commit-to-apply lag; proposal, ready, and outbound queue bytes/items/wait; admission outcomes; RPC/deadline/TLS/auth failures; goroutine/OS-thread/GC/native-memory/FD pressure; RocksDB errors, stalls, WAL/snapshot/compaction activity; snapshot/repair progress; and fault-test seed/trace correlation. Metrics/traces must not become a shared lock or unbounded memory queue that changes Raft safety under pressure. These expectations refine, but do not replace, [Stoneforge security observability](../architecture/09-security-and-transport.md) and [operations/SLO requirements](../architecture/12-operations-and-slo.md).

## Test and fault-injection posture

Go supplies useful baseline tools:

- `go test ./...` executes unit/integration tests; `go test -race` instruments exercised code to detect runtime data races, but only reports races reached by the workload and has overhead. [Go race detector](https://go.dev/doc/articles/race_detector)
- Native fuzzing uses `testing.F`; targets should be deterministic and fast, and discovered inputs become a regression corpus. [Go fuzzing](https://go.dev/doc/security/fuzz/)
- The standard `testing` package supports test deadlines, cleanup, parallel tests, benchmarks, and fuzz targets. [Go `testing` package](https://pkg.go.dev/testing)

They do **not** provide deterministic distributed fault testing. The test architecture must inject a clock, random source/seed, Raft message network, stream scheduler, durable-store operations, RocksDB wrapper, filesystem/process-kill boundary, and membership/snapshot transfer controls. Test doubles must model the relevant completion boundaries rather than merely return success synchronously. A test must retain its seed, schedule, configuration, message trace, persistence trace, client history, indices, checksums, metrics, and recovered artifacts when an oracle fails.

Required deterministic campaigns include: message loss/duplication/reordering/partition; tick and election control; crash before/after every hard-state/log/`Ready` acknowledgement and RocksDB write boundary; snapshot creation/install/truncation; disk full/corruption; delayed/cancelled RPC and stream teardown; fair-scheduler hot/cold interference; learner/joint/final membership; PreVote and CheckQuorum/readiness behavior; and TLS identity/rotation/revocation. Process-level tests must add real gRPC, mTLS, native RocksDB, and controlled network/disk failures. Every campaign needs Stoneforge's client-history, membership, checksum, metadata, and audit oracles—not merely a lack of panics. The authoritative detailed cases and stopping rules are [the fault-injection plan](../testing/fault-injection-plan.md).

## Packaging, maintenance, licensing, and security

A Go implementation can support standalone binaries and an embedded Go API, but CGO makes “single static binary” an assumption to prove rather than a property of Go. Packaging evidence must cover Linux distributions/libc variants, macOS and Windows if supported, CPU architectures, RocksDB and compression libraries, C++ runtime, certificate trust stores, filesystem semantics, and container/base-image provenance. The same engine behavior, on-disk format, resource limits, shutdown semantics, and security policy must be exercised for local embedded, embedded distributed-node, and standalone profiles; packaging may not create a semantic bypass. [Stoneforge deployment profiles](../architecture/11-deployment-models.md)

Go modules record requirements in `go.mod` and downloaded-content checksums in `go.sum`; both should be committed. Go's checksum mechanism verifies downloaded module content, but it is not known-vulnerability scanning, and `replace` directives bypass external-module authentication. [Go module reference](https://go.dev/ref/mod), [Go dependency management](https://go.dev/doc/modules/managing-dependencies) A release process therefore needs pinned module versions, reviewed `replace`/fork policy, reproducible builds, SBOM generation for Go and native dependencies, signature/provenance verification, dependency/license inventory, and continuous vulnerability monitoring (for example, Go's official [`govulncheck`](https://go.dev/security/vuln/) plus the native OS/package ecosystem).

Maintenance is an evidence item, not a repository-star or historical-commit claim. For each pinned candidate, record maintainers/releases, issue and security-response process, release signing/provenance, Go/RocksDB compatibility policy, CVE response path, required patches/forks, and an owner for updates. Licensing review must include direct/transitive Go modules, generator/protoc tooling, `grocksdb`, RocksDB, compression libraries, base images, and any distributed source/binary modifications. Apache-2.0 components (etcd-io/raft, grpc-go, protobuf-go, Prometheus client_golang, OpenTelemetry-Go) and MPL-2.0 HashiCorp Raft have materially different notices and modification obligations; `grocksdb`'s MIT license does not eliminate obligations for its native dependencies.

## Open questions and validation experiments

No experiment below is recorded as executed. Each must use a pinned source revision/version and build manifest, fixed topology/configuration, bounded duration, pass/fail oracle, seed/artifacts, and an explicit cleanup/recovery procedure.

| ID | Experiment and acceptance evidence | Addresses |
| --- | --- | --- |
| GO-RAFT-01 | Implement the same minimal `ConsensusAdapter` contract for each candidate: persistent hard state/log, snapshot metadata, deterministic ticks, outbound opaque messages, committed-entry apply, membership, and safe-read readiness. Kill/restart before and after every durability acknowledgement; recovered state must satisfy `applied_index`/state agreement and acknowledged-history oracle. | Candidate API/persistence/safe-read fit |
| GO-RAFT-02 | Run N independently scheduled groups across three test nodes under hot/cold load, partitions, follower rejoin, learner/joint/final changes, and snapshot catch-up. Measure and cap per-group/global queues, goroutines, timers, memory, CPU, OS threads, and cold-range heartbeat/election delay. | Multi-Raft scaling, PreVote/CheckQuorum, fairness |
| GO-STORE-01 | Build a version matrix for grocksdb, RocksDB, native dependencies, and target images/architectures. Verify ABI/load behavior, synchronous WAL/apply behavior, checkpoints, iterators, error paths, and restart compatibility for the exact release artifacts. | CGO/ABI/build portability |
| GO-STORE-02 | Perform leak/soak and forced-cancellation tests around iterators, batches, snapshots, compactions, and failed calls. Establish bounded native heap/FD/OS-thread growth and no use-after-close under `-race` where Go-visible. | Native lifetime and shutdown |
| GO-RPC-01 | Generate and exercise the existing proto designs with maximum-size/one-over-size, malformed, compressed, and cancellation cases. Verify allocation caps before decode, deadline propagation, one-writer stream ownership, clean teardown, and explicit permanent-vs-temporary admission results. | protobuf/grpc resource and cancellation behavior |
| GO-SEC-01 | Use a test CA and real grpc-go credentials for valid/invalid chain, SAN/URI identity, wrong cluster, expired/rotated/revoked client and peer certificates, and bootstrap substitution. Verify fail-closed transport admission and redacted audit evidence. | TLS/mTLS and Stoneforge identity layers |
| GO-TEST-01 | Run race, fuzz, deterministic simulation, and process-level nemesis suites repeatedly with recorded seeds. Fuzz parsers, envelope decoders, log/snapshot metadata, and state-machine invariants; minimize and permanently retain failures. | Tooling coverage and reproducibility |
| GO-PKG-01 | Produce repeatable embedded and standalone artifacts with SBOMs and license/vulnerability reports; upgrade/downgrade a pinned module/native library in a compatibility harness and prove rollback/recovery behavior. | Packaging, supply chain, maintenance |

A later decision record may compare measured results from these experiments against the same Stoneforge requirements and against non-Go alternatives. Until then, all Go-specific choices in this evaluation remain **Open**.
