# Technical references

Stoneforge uses external systems as implementation references, not as implicit contracts. Project behavior is defined by accepted ADRs, design documents, code, and tests in this repository.

## Attribution policy

- Safety-sensitive claims should cite primary protocol or storage-engine sources.
- Production-system documentation may illustrate a proven pattern, but adopting that pattern requires a Stoneforge decision.
- External text, diagrams, tables, or code must not be copied unless licensing and attribution allow it.
- Benchmark figures require a reproducible workload, environment, configuration, date, and raw result location.
- When an external recommendation conflicts with a Stoneforge decision, the ADR is authoritative for Stoneforge.

Access dates below reflect the initial documentation pass on 2026-08-29.

## Foundational sources

| Source | Relevant material | Used by |
| --- | --- | --- |
| Diego Ongaro and John Ousterhout, [In Search of an Understandable Consensus Algorithm (Extended Version)](https://raft.github.io/raft.pdf) | Raft safety, election, log replication, snapshots, client deduplication, and membership changes | Consensus, consistency, reconfiguration, testing |
| RocksDB, [Write-Ahead Log](https://github.com/facebook/rocksdb/wiki/Write-Ahead-Log-%28WAL%29) | WAL lifecycle, column-family interactions, and durability considerations | Storage, recovery, disk pressure |
| RocksDB, [Write Stalls](https://github.com/facebook/rocksdb/wiki/Write-Stalls) | LSM backpressure and stall conditions | Storage, admission control, operations |
| RocksDB, [Checkpoints](https://github.com/facebook/rocksdb/wiki/Checkpoints) | Local consistent checkpoint mechanics | Snapshots and backup design |
| gRPC, [Core concepts](https://grpc.io/docs/what-is-grpc/core-concepts/) | Unary and streaming RPC behavior | Client and internal transport design |

## Production-system references

| Source | Relevant material | Stoneforge use |
| --- | --- | --- |
| TiKV, [Architecture](https://tikv.org/docs/5.1/reference/architecture/overview/) | Regions, per-region Raft, RocksDB-backed state, placement-driver separation | Ordered ranges and multi-Raft component model |
| TiKV, [Scheduling](https://tikv.org/docs/6.1/reference/architecture/scheduling/) | Heartbeats, topology labels, balancing and scheduler limits | Placement and maintenance controller |
| TiKV, [Raft Engine](https://github.com/tikv/raft-engine/blob/master/README.md) | Append-oriented Raft-log persistence and group commit | Motivation to isolate Raft persistence behind an abstraction |
| Cockroach Labs, [CockroachDB: The Resilient Geo-Distributed SQL Database](https://www.cockroachlabs.com/pdf/cockroachdb-the-resilient-geo-distributed-sql-database-sigmod-2020.pdf) | Ordered ranges, replicated metadata, routing, leases, rebalancing | Range descriptors, stale-route correction, control plane |
| CockroachDB, [Hot ranges](https://www.cockroachlabs.com/docs/v24.2/ui-hot-ranges-page) | Load hot spots and load-based splitting | Future hot-range mitigation |
| etcd, [Persistent storage files](https://etcd.io/docs/v3.7/learning/persistent-storage-files/) | WAL, snapshots, backend, consistent-index recovery boundary | Applied-index and crash-replay design |
| etcd, [v3.5 data inconsistency postmortem](https://github.com/etcd-io/etcd/blob/main/Documentation/postmortems/v3.5-data-inconsistency.md) | Crash windows between backend apply and consistent-index persistence | Atomic apply invariants and fault injection |
| etcd, [Maintenance](https://etcd.io/docs/v3.8/op-guide/maintenance/) | Snapshot count, compaction, defragmentation and disk quotas | Operational maintenance and disk-exhaustion planning |
| FoundationDB, [Data distributor internals](https://github.com/apple/foundationdb/blob/main/design/data-distributor-internals.md) | Range movement, ownership transition, and delayed cleanup | Replica movement and range-transition workflows |
| YugabyteDB, [Architecture](https://docs.yugabyte.com/stable/architecture/) | Tablet-based distributed storage and Raft replication | Comparative range/tablet architecture |

## Source interpretation

These references establish that ordered-range multi-Raft architectures, versioned routing metadata, learner-based movement, and explicit recovery boundaries are proven design patterns. They do not determine Stoneforge's exact wire format, storage layout, timeout values, scheduler policy, or API compatibility guarantees. Those decisions remain documented in Stoneforge ADRs and design specifications.

## Implementation-ecosystem sources

The [technology evaluations](evaluations/README.md) contain the claim-level assessment, limitations, and experiment handoff. The following primary sources were added for that research and accessed on 2026-09-01. Their inclusion records candidates; it does not select a language or dependency.

| Ecosystem | Primary sources | Evaluation use |
| --- | --- | --- |
| RocksDB / JVM | RocksDB [RocksJava basics](https://github.com/facebook/rocksdb/wiki/RocksJava-Basics), [platform requirements](https://github.com/facebook/rocksdb/wiki/Platform-Requirements), and [releases](https://github.com/facebook/rocksdb/releases) | JNI/native packaging, engine API, platform, and version investigation |
| JVM Raft | [Apache Ratis](https://github.com/apache/ratis), [SOFAJRaft](https://github.com/sofastack/sofa-jraft), [Atomix archive notice](https://github.com/atomix/atomix), and [Copycat archive](https://github.com/atomix/copycat) | JVM candidate identity, architecture, release/maintenance, and exclusion research |
| JVM RPC/runtime | [gRPC Java](https://grpc.github.io/grpc-java/), [gRPC Kotlin](https://github.com/grpc/grpc-kotlin), [protobuf Java](https://protobuf.dev/reference/java/java-generated/), [Kotlin coroutines](https://kotlinlang.org/docs/coroutines-overview.html), and [JEP 444](https://openjdk.org/jeps/444) | RPC/code generation, compatibility, scheduling, and cancellation research |
| JVM operations/testing | [Micrometer JVM metrics](https://docs.micrometer.io/micrometer/reference/reference/jvm.html), [JUnit](https://junit.org/junit5/docs/current/user-guide/), [jqwik](https://github.com/jqwik-team/jqwik), [Testcontainers](https://testcontainers.com/), and [JMH](https://github.com/openjdk/jmh) | Observability, property/integration testing, and microbenchmark boundaries |
| Go Raft/storage | [etcd Raft](https://github.com/etcd-io/raft), [HashiCorp Raft](https://github.com/hashicorp/raft), RocksDB [language bindings](https://github.com/facebook/rocksdb/blob/main/LANGUAGE-BINDINGS.md), and [`linxGnu/grocksdb`](https://github.com/linxGnu/grocksdb) | Caller-owned versus framework-owned consensus and cgo RocksDB integration |
| Go RPC/runtime | [gRPC Go](https://github.com/grpc/grpc-go), [protobuf-go](https://github.com/protocolbuffers/protobuf-go), Go [`context`](https://pkg.go.dev/context), [race detector](https://go.dev/doc/articles/race_detector), and [fuzzing](https://go.dev/doc/security/fuzz/) | RPC, protobuf, cancellation, concurrency, race, and fuzz support |
| Go operations | [Prometheus client_golang](https://github.com/prometheus/client_golang), [OpenTelemetry Go](https://opentelemetry.io/docs/languages/go/), and [Go module reference](https://go.dev/ref/mod) | Metrics/tracing, dependency locking, packaging, and supply-chain research |
| Rust Raft/storage | [TiKV raft-rs](https://github.com/tikv/raft-rs), [OpenRaft](https://github.com/databendlabs/openraft), and [`rust-rocksdb`](https://github.com/rust-rocksdb/rust-rocksdb) | Rust consensus API, storage traits, native RocksDB build, and version-risk research |
| Rust RPC/runtime | [gRPC Rust](https://grpc.io/docs/languages/rust/), [Tonic](https://docs.rs/tonic/latest/tonic/), [Tokio](https://tokio.rs/tokio/tutorial), and [`tracing`](https://docs.rs/tracing/latest/tracing/) | RPC/protobuf generation, TLS/runtime, blocking-work isolation, and observability |
| Rust testing/operations | [Proptest](https://docs.rs/proptest/latest/proptest/), [Loom](https://docs.rs/loom/latest/loom/), and [OpenTelemetry Rust](https://opentelemetry.io/docs/languages/rust/) | Property/concurrency testing and telemetry maturity boundaries |
