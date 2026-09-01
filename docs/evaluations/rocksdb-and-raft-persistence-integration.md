# RocksDB and Raft persistence integration

> **Status: source assessment and evidence handoff — no physical Raft-log backend, queue policy, or device layout selected.**

- **Assessment date:** 2026-09-01
- **Owning storage decisions:** [ADR 0004](../adr/0004-rocksdb-layout-and-durability.md), [ADR 0013](../adr/0013-raft-log-backend-and-io-isolation.md)
- **Related evaluation:** [ADR 0003 Raft-library evaluation](0003-raft-library-evaluation.md)

## Purpose

Stoneforge has selected RocksDB as the local replicated state-machine engine. It has not selected where the Raft log and hard state live physically. This document compares the integration surfaces exposed by Kotlin/JVM, Go, and Rust libraries and hands unresolved questions to ADR 0013's empirical program.

`raft_log` remains a logical namespace. Availability of a RocksDB binding, a Raft library's default log store, or a convenient atomic-write API does not prove that a shared RocksDB instance, separate RocksDB instance, dedicated append-only engine, or separate device is the correct production layout.

## Preserved invariants

- A successful strong mutation is acknowledged only after quorum commitment and Stoneforge's required durable local apply boundary.
- User state and durable applied progress are persisted atomically in the RocksDB state-machine store.
- Hard state and log entries are persisted before dependent Raft messages are sent when required by the selected Raft integration contract.
- Restart reconciles Raft commit, log, snapshot, state-machine applied progress, descriptor/configuration identity, and local fences without guessing.
- Snapshot activation is staged, verified, crash-safe, and authoritative only after its durable activation point.
- Corrupt, missing, or incompatible local state is quarantined and recovered from a valid quorum/snapshot source.
- One range's compaction, WAL, fsync, snapshot, repair, or device pressure must not create unbounded interference for another range's consensus control path.
- Migration, rollback, mixed-version operation, backup, and recovery tooling preserve readable durable formats or reject startup clearly.

## State-machine binding assessment

| Ecosystem | Candidate binding | Useful integration surfaces | Operational risks requiring proof |
| --- | --- | --- | --- |
| Kotlin/JVM | Official RocksJava via `org.rocksdb:rocksdbjni` | Write batches, column families, snapshots/checkpoints, iterators, sync/write options, properties/statistics, and JNI access to RocksDB | Native artifact loading, C++ crash containment, off-heap/native memory accounting, direct-buffer lifetime, packaged RocksDB version/build flags, JNI blocking, platform/libc coverage |
| Go | `github.com/linxGnu/grocksdb` | Go wrapper over the RocksDB C API with databases, column families, batches, iterators, snapshots, checkpoints, options, and properties exposed by the binding | Third-party binding, cgo/compiler/native ABI, exact C-API coverage, RocksDB/binding version pairing, cross-build limitations, native object lifetime and memory accounting |
| Rust | `rust-rocksdb/rust-rocksdb` | Rust API over RocksDB with database/column-family modes, batches, iterators, snapshots/checkpoints and build-time native features | C++ source build/linking, bindgen/libclang and compression dependencies, feature/LLVM compatibility, unsafe/native failure boundary, column-family mode constraints, long build and platform matrix |

Each path reuses RocksDB rather than reimplementing its storage API. The binding remains replaceable behind a Stoneforge storage adapter so public commands, durable application encodings, snapshots, and recovery checks do not depend on wrapper-specific types.

## Raft persistence ownership

| Raft candidate | Integration shape to verify | ADR 0013 concern |
| --- | --- | --- |
| Apache Ratis | Determine ownership and replacement points for Raft log, metadata, state-machine storage, snapshots, durability callbacks, and transport modules | A library-provided log implementation must be compared rather than adopted implicitly; format and I/O interference need evidence |
| SOFAJRaft | Determine log/storage interfaces, RocksDB assumptions, batching/fsync behavior, snapshot hooks, and multi-group worker ownership | Existing RocksDB or log defaults cannot silently become Stoneforge's production layout |
| etcd Raft | Caller processes Ready state and owns persistence, message send, apply, and snapshot integration | Provides control useful for experiments but no backend; Stoneforge must design, implement, and prove ordering and recovery |
| HashiCorp Raft | Library consumes `LogStore`, `StableStore`, snapshot store, transport, and FSM implementations | Store interfaces may simplify integration but can impose a durable model and process/group ownership that must fit multi-Raft scheduling |
| raft-rs | Caller-owned Ready/storage/transport model similar to TiKV-style integration | Provides no automatic backend decision; all batching, durability, snapshot, and scheduler behavior remains Stoneforge work |
| OpenRaft | Application implements documented storage and network traits around an async core | Trait/API convenience does not settle physical log format or I/O layout; pre-1.0 format/API evolution affects migration planning |

Go and Rust rows are comparative research under the current JVM-compatible ADR 0003 boundary.

## Logical storage responsibilities

A future implementation should keep these responsibilities explicit even if a candidate maps several of them to one engine:

| Logical responsibility | Required behavior |
| --- | --- |
| Raft hard state | Persist term/vote and other required consensus metadata with the ordering demanded by the library contract. |
| Raft log | Ordered append, overwrite/truncation where valid, checksummed recovery, bounded batching, and snapshot compaction. |
| Committed/apply progress | Never claim local state beyond what is durably reflected; reconcile with snapshots and state-machine applied progress. |
| Replicated state machine | RocksDB-backed user and system state with atomic durable applied metadata. |
| Snapshot staging | Separate receiving/staging identity, checksums, manifest, operation lease/fence, and atomic activation. |
| Local descriptor/fences | Durable serving and removal fences that prevent stale disks from becoming authority. |
| Idempotency/policy/profile state | Included in state-machine atomicity, snapshot, recovery, and split handoff. |
| Backup pins/manifests | Protect immutable artifacts independently of later topology cleanup. |

## Candidate-neutral experiment layouts

The later ADR 0013 evaluation may compare, without assuming a winner:

1. logical Raft log and state machine in one RocksDB instance with explicit column-family/keyspace separation;
2. separate RocksDB instances for consensus and state-machine state;
3. RocksDB state machine plus a dedicated append-oriented Raft-log engine;
4. the above with shared versus physically isolated devices where the reference environment permits meaningful comparison; and
5. another reviewed layout that satisfies the same durability, compatibility, and operational requirements.

Every layout must use matched hardware, topology, workload, durability flags, batching, compression, cache/memory budgets, fault schedule, measurement window, and artifact retention.

## Handoff to `LOG-01`–`LOG-07`

Source review does not satisfy any evidence row.

| Planned evidence | Question this evaluation supplies | Empirical work still required |
| --- | --- | --- |
| `LOG-01` | Candidate persistence APIs and ownership points | Kill/power-loss tests around hard-state/log append acknowledgement and recovery reconciliation |
| `LOG-02` | Snapshot, truncation, checkpoint, and fsync surfaces | Partial persistence, fsync pressure, snapshot/install/truncation/restart campaign |
| `LOG-03` | Error and corruption reporting surfaces | Device error, corruption, disk exhaustion, quarantine, source validation, and repair campaign |
| `LOG-04` | Candidate cache/WAL/compaction/fsync and metrics controls | Matched hot-range storage pressure while measuring cold-range append, heartbeat, election, readiness, and foreground tails |
| `LOG-05` | Group/transport queue and scheduling hooks | Bounded queue, control priority, peer saturation, admission, and cold-range progress campaign after ADR 0016 inputs |
| `LOG-06` | Format/version ownership and tooling | Migration, mixed-version, rollback, old-tool restore, and incompatible-start rejection |
| `LOG-07` | Whether engine/device placement can be configured comparably | Matched shared-engine, separate-engine, shared-device, and isolated-device runs on declared hardware |

## Metrics and diagnostics required from every layout

- log append, sync, batch, and truncation latency and bytes;
- hard-state persistence outcomes;
- commit-to-apply delay and acknowledgement boundary;
- WAL bytes, sync time, write stalls, compaction debt, L0 state, cache/memory use, and background errors;
- per-range and global proposal/append/apply/snapshot queues;
- heartbeat/vote delay, election rate, leader readiness, replication lag, and snapshot progress;
- process heap plus native/off-heap memory and allocator behavior;
- device IOPS, throughput, queue depth, utilization, flush/discard behavior, and error state;
- format, engine, binding, compiler/runtime, compression, and feature versions; and
- recovery decision, quarantine reason, checksums, and retained failure artifacts.

## Build and supply-chain requirements

For every binding and native layout, retain:

- exact language runtime, wrapper/library coordinates, RocksDB source/tag, compiler, linker, libc, compression libraries, and build flags;
- hashes/provenance for native libraries or source archives;
- license and notices for RocksDB, wrappers, compression libraries, and bundled runtime components;
- target OS/CPU matrix and whether native artifacts are bundled, dynamically linked, or built from source;
- SBOM and vulnerability-scan output;
- startup diagnostics reporting the effective native engine version and critical options; and
- a recovery tool that uses a compatible format/runtime independently of the normal server process.

## Primary sources

All sources accessed 2026-09-01.

- RocksDB [language bindings](https://github.com/facebook/rocksdb/blob/main/LANGUAGE-BINDINGS.md), [RocksJava basics](https://github.com/facebook/rocksdb/wiki/RocksJava-Basics), [write batches](https://github.com/facebook/rocksdb/wiki/Basic-Operations), [WAL](https://github.com/facebook/rocksdb/wiki/Write-Ahead-Log-%28WAL%29), [checkpoints](https://github.com/facebook/rocksdb/wiki/Checkpoints), and [write stalls](https://github.com/facebook/rocksdb/wiki/Write-Stalls)
- [`linxGnu/grocksdb`](https://github.com/linxGnu/grocksdb)
- [`rust-rocksdb/rust-rocksdb`](https://github.com/rust-rocksdb/rust-rocksdb)
- Candidate Raft sources listed by [ADR 0003 Raft-library evaluation](0003-raft-library-evaluation.md)
- [ADR 0013 decision package](../decisions/0013-raft-log-io-isolation-decision-package.md) and [Performance methodology](../testing/performance-methodology.md)

## Explicit non-findings

This document does not:

- choose RocksDB-backed or dedicated Raft logging;
- choose a dedicated append-only engine;
- choose shared or separate RocksDB instances;
- choose engine-level or physical-device isolation;
- choose batching, fsync, queue, cache, memory, admission, or fairness values;
- claim that any language avoids native RocksDB operational risk;
- claim a durability, recovery, compatibility, or performance result;
- satisfy `LOG-01`–`LOG-07`; or
- change ADR 0013's Proposed status, release impact, or evidence dependencies.

## Disposition

The ecosystem research identifies reusable storage bindings and Raft persistence interfaces, but all physical placement and performance conclusions remain deferred. Future implementation tasks should first create replaceable storage and consensus adapters plus matched fault/performance harnesses, then use retained evidence to propose an ADR 0013 backend decision.
