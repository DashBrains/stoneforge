# ADR 0004: RocksDB layout and durability

- **Status:** Accepted
- **Date:** 2026-08-29
- **Superseded in part by:** [ADR 0013](0013-raft-log-backend-and-io-isolation.md) reopens only the physical Raft-log backend; RocksDB state-machine durability and logical separation remain accepted.

## Context

Each node needs a local engine for replicated user state, per-range Raft state, snapshots, and operational metadata. The system must recover unambiguously after process and host failures while avoiding accidental coupling between user-key iteration and internal metadata.

## Decision

Use RocksDB as the node-local persistent store. A single node database contains logically separate column families or equivalent key prefixes for:

| Namespace | Contents | Replication authority |
| --- | --- | --- |
| `data` | Current user key-value state, namespaced by range | the range state machine |
| `raft_log` | Raft entries, keyed by range and log index | the consensus adapter |
| `raft_meta` | hard state, applied index, truncated index, and library metadata | the consensus adapter and replica recovery path |
| `range_meta` | committed descriptors and local replica state | the replicated metadata/range state machine |
| `snapshots` | snapshot manifests and durable snapshot payload references | snapshot lifecycle |
| `local_meta` | node identity, store format version, and non-replicated operational state | node bootstrap and operations |

The physical key encoding must begin with a namespace discriminator and use order-preserving range and user-key components where scans require it. User requests cannot address internal namespaces.

A replica acknowledges a Raft durability callback only after the required Raft log entries and hard state have been written durably according to the configured sync policy. A state-machine command is externally acknowledged only after it is committed by Raft and its applied result, including its applied-index marker, is atomically durable. Recovery uses the durable applied index to avoid replaying already-applied commands or exposing an applied state ahead of durable consensus metadata.

Snapshots are self-describing checkpoints that identify the range, descriptor generation, routing epoch, applied Raft index and term, and data format version. Installation stages data before atomically marking the snapshot active; partial snapshots are never serving state.

## Consequences

- Storage correctness is reviewed at explicit log, hard-state, apply, and snapshot boundaries.
- RocksDB writes may batch data and metadata only when doing so preserves the stated atomicity and ordering.
- Compaction and cleanup must retain state needed by lagging replicas until a valid snapshot or log path is available.
- Local metadata is never replicated as user data and must not be copied into a different node identity without an explicit recovery procedure.

## Resolved directions

- RocksDB is the local persistent storage engine.
- Replicated data, Raft state, snapshots, and node-local metadata use separate logical namespaces.
- Client write success requires a committed and durably applied state-machine result.

## Open implementation choices

- Exact column-family versus prefix layout, key codec, and comparator configuration.
- Sync policy, WAL options, encryption-at-rest integration, and fsync batching budget.
- Compaction tuning, backup mechanism, and snapshot file transport.
- MVCC version encoding and history retention are deferred extensions, not part of the V1 state layout.
