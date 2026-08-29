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
