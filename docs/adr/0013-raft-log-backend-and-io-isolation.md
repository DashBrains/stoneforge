# ADR 0013: Raft log backend and I/O isolation

- **Status:** Proposed
- **Date:** 2026-08-29
- **Supersedes:** The unconditional physical `raft_log` placement in ADR 0004; ADR 0004's RocksDB state-machine durability and logical-separation decisions remain accepted.
- **Release impact:** The Raft-log backend and its durability contract must be accepted before production storage formats are frozen.

## Context

ADR 0004 places `raft_log` in the node's RocksDB database, and the selected methodology continues to treat a RocksDB-backed versus dedicated append-only Raft log as an evidence question, not a chosen backend. One shared RocksDB instance can couple range-independent consensus latency through shared WAL, write stalls, compaction, fsync queueing, and device contention. A dedicated engine can isolate some paths but adds recovery, migration, and operational complexity.

## Reconciliation decision

Until this ADR is accepted, `raft_log` is a logical storage area rather than an accepted physical RocksDB placement. RocksDB remains the accepted local state-machine engine, and the atomic applied-state boundary from ADR 0004 remains unchanged.

## Gate-A selected evaluation methodology

Benchmark evidence must support any eventual choice among a RocksDB-backed log, a dedicated append-only engine, or another reviewed backend. Evaluation must include:

- durable append and hard-state ordering;
- fsync, truncation, snapshot, and restart semantics;
- cross-range compaction/WAL/write-stall propagation;
- Raft acknowledgement and heartbeat tail latency;
- election-to-current-term-commit and linearizable-read-readiness latency under storage pressure;
- bounded queues, admission quotas, and scheduling fairness;
- recovery coordination and corruption isolation;
- format migration and rollback;
- operational complexity and observability; and
- whether engine or physical-device isolation is required on the reference topology.

**Gate-A selected direction (methodology only):** defer any backend, queue-policy, or physical-device-layout selection. First obtain ADR 0016's selected admission, queue-accounting, and scheduler/fairness inputs, then run a reproducible comparative evaluation of RocksDB-backed, dedicated append-only, and other reviewed layouts using identical durability settings, workloads, faults, topology, tail/control-path measures, recovery tests, and retained artifacts. This is the complete Gate-A direction for ADR 0013 at this stage: it intentionally selects no backend or layout. All comparative evidence remains planned, and no storage-format or release-impact change is authorized.

## Required verification

Performance tests must place a hot range under compaction, WAL, and fsync pressure while measuring append acknowledgement, heartbeat, election, election-to-current-term-commit/read-readiness, and foreground latency for a cold range on the same node. Fault tests must cover backend failure, partial persistence, restart reconciliation, snapshot/log truncation, and disk exhaustion.

The [RocksDB and Raft persistence integration evaluation](../evaluations/rocksdb-and-raft-persistence-integration.md) records source-level binding and Raft-storage interface facts and maps them to `LOG-01`–`LOG-07`. It is an evidence handoff only: it selects no backend, queue policy, engine/device isolation, or layout and satisfies none of the required empirical evidence.
