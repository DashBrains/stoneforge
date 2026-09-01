# Stoneforge system overview

> **Status:** proposed architecture. Stoneforge is not yet a distributed database.

Stoneforge is intended to be a highly available, ordered key-value store built from many independently replicated **ranges**. A range owns one contiguous half-open interval of an unsigned byte-key space and is replicated by one Raft group. RocksDB is the local durable state-machine store on each replica. The design aims to scale by adding ranges, rather than by making one consensus group arbitrarily large.

This document is the architectural baseline; companion decisions belong in [ADRs](../adr/) and wire-level details belong in the [API documentation](../api/).

## Current implementation versus target

| Area | Current repository | Target architecture |
| --- | --- | --- |
| Storage | A local Kotlin benchmark opens one `TransactionDB` at `./data` and performs random `put`/`get` operations. | One RocksDB instance per node, with durable metadata and per-range state exposed through column families or carefully namespaced keys. |
| Replication | None. `WriteOptions.setSync(true)` only requests local WAL durability. | A Raft group per range, quorum-committed before an acknowledged linearizable write. |
| Routing | None. | A replicated range directory maps byte keys to range descriptors and routing epochs. |
| Availability | A single local process. | Replicas spread across failure domains; a range remains writable with a quorum and readable according to the selected consistency mode. |
| API | No server or public protocol. | Byte-oriented point operations and ordered scans with explicit consistency and routing preconditions. |
| Recovery | RocksDB's local recovery only. | Deterministic recovery of Raft, state machine, range metadata, and snapshots after process/node replacement. |

The existing benchmark must not be treated as an implementation of the guarantees described below. In particular, local synchronous writes do **not** supply distributed durability, quorum acknowledgement, fencing, or linearizable reads.

## V1 scope and non-goals

V1 is deliberately a namespace-aware, ordered KV service without a full multi-tenant authorization or quota system:

- namespace-scoped byte keys and byte values; point `Get`, `Put`, `Delete`, conditional mutation, and single-range ordered scans;
- range-local linearizable writes, leader reads, and bounded/stale replica reads with an explicit mode;
- manual or policy-triggered range splits, replica replacement, snapshots, and Raft membership changes;
- a strongly consistent system range/directory that bootstraps and routes user ranges.

V1 excludes:

- multi-range transactions, serializable cross-range scans, secondary indexes, SQL, and server-side computation;
- range merges, online encryption-key rotation, changefeeds, geo-replicated asynchronous disaster recovery, and arbitrary user-defined comparators;
- “best effort” acknowledgement semantics. A successful strong write means quorum commitment and durable application as defined in [storage and recovery](05-storage-and-recovery.md).

> **Gate-A-selected Proposed boundary — tenancy and quotas:** [ADR 0008](../adr/0008-authorization-resource-boundaries.md) selects metadata-versioned namespace/action/span client policy, distinct range-assignment peer capability, and current authorization before retained-result disclosure. [ADR 0016](../adr/0016-resource-limits-and-admission-contract.md) selects a committed versioned resource-limit profile and layered enforcement. Credential field/wire details, optional external identity integration, namespace-administration product shape, numerical quotas, and any per-tenant product remain non-final and must be resolved and verified before an externally consumable API is frozen.

## Architectural shape

```mermaid
flowchart TB
    client[Client]
    client -->|directory bootstrap / descriptor lookup| dir[System range / range directory]
    client -->|key, routing epoch, consistency mode| leader[Range R leader]
    leader -->|Raft AppendEntries| f1[Replica A]
    leader -->|Raft AppendEntries| f2[Replica B]
    leader -->|Raft AppendEntries| f3[Replica C]
    leader -->|apply committed command| db1[(RocksDB)]
    f1 --> db2[(RocksDB)]
    f2 --> db3[(RocksDB)]
    leader -. stale descriptor / moved range .-> client
```

A **node** hosts zero or more range replicas. A **range** is a logical shard with stable `range_id`; its key bounds and replica membership change only through replicated metadata transitions. A **replica** is a member of exactly one range's Raft configuration. An individual RocksDB database is never a consensus authority: it is the deterministic local materialization of committed Raft entries plus local Raft metadata.

## Data and control planes

| Plane | Responsibility | Consistency boundary |
| --- | --- | --- |
| Data plane | Client key operations, Raft replication, local apply, scans, snapshots, and range serving. | The range's Raft group. |
| Control plane | Node identity/liveness, placement intent, range descriptors, split intent/finalization, and bootstrap discovery. | The system range (itself a Raft-replicated range). |

Control-plane decisions become effective in the data plane only through fenced, replicated transitions. A placement controller may **propose** a replica move, but it cannot declare a replica a voter by itself. Similarly, a directory descriptor may advertise a post-split child only after the parent has committed the split boundary. See [routing and control plane](02-routing-and-control-plane.md).

## System-wide invariants

These are correctness properties, not operational aspirations:

1. **Unique ownership:** at every committed routing epoch, each user key belongs to exactly one serving range; range intervals are half-open and non-overlapping.
2. **Fenced serving:** a replica serves a request only when it is a current member of the descriptor/configuration and the request's routing epoch is accepted for that range.
3. **Committed-state only:** user-visible strong writes and reads never observe uncommitted Raft log entries.
4. **Deterministic application:** every replica applies the same committed command sequence to the same logical state and records the same applied index.
5. **No premature acknowledgement:** a linearizable write is acknowledged only after the leader has committed it under the active Raft configuration and the leader has made it visible through the apply path.
6. **Safe reconfiguration:** voter changes use Raft joint consensus; no configuration transition can create two disjoint write quorums.
7. **Crash recoverability:** after restart, a replica never reports an applied index greater than the state atomically persisted with that index.

The following documents turn these properties into concrete protocols: [key model and consistency](01-key-model-and-consistency.md), [Raft replication](03-raft-replication-and-membership.md), [range lifecycle](04-range-lifecycle-and-splits.md), and [storage/recovery](05-storage-and-recovery.md).

## Design references

Safety-critical consensus behavior follows the original Raft work, not a simplified blog description:

- Diego Ongaro and John Ousterhout, [*In Search of an Understandable Consensus Algorithm*](https://raft.github.io/raft.pdf), including the joint-consensus membership-change protocol.
- Diego Ongaro, [*Consensus: Bridging Theory and Practice*](https://web.stanford.edu/~ouster/cgi-bin/papers/OngaroPhD.pdf), especially the formal treatment of Raft reconfiguration and linearizable reads.
- RocksDB's primary documentation on [transactions](https://github.com/facebook/rocksdb/wiki/Transactions) and [WAL durability](https://github.com/facebook/rocksdb/wiki/Write-Ahead-Log) is relevant to local persistence, but does not replace distributed consensus.
