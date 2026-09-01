# Storage and recovery

RocksDB is the durable local state-machine engine, not the replication protocol. Raft establishes the committed command order; the storage layer must make local log, state-machine, metadata, and snapshots recoverable without claiming an index that its key/value state does not contain. This document defines the required atomic boundary for V1.

Primary RocksDB references are the upstream [write-ahead log documentation](https://github.com/facebook/rocksdb/wiki/Write-Ahead-Log), [atomic flush documentation](https://github.com/facebook/rocksdb/wiki/Atomic-Flush), and [checkpoint API](https://github.com/facebook/rocksdb/wiki/Checkpoints). These features must be validated against the exact RocksDB JNI version and filesystem durability model deployed by Stoneforge.

## Local layout

V1 should use one RocksDB database directory per node. Logical separation may use column families or a collision-proof internal key codec, but the mapping must ensure that user keys cannot address metadata.

| Logical area | Contents | Durability role |
| --- | --- | --- |
| `user/<range_id>` | User key/value state for one range. | Materialized committed state. |
| `meta/<range_id>` | Descriptor, lifecycle, applied index/term, session/sequence ledger records, high-water/floor tombstones and replicated GC progress, snapshot manifest, and `BackupPin` records. | Fences apply/recovery and proof/artifact retention. |
| `raftlog/<range_id>` | Logical Raft entries and truncation markers; physical backend remains open in [ADR 0013](../adr/0013-raft-log-backend-and-io-isolation.md). | Reconstructs consensus suffix. |
| `system` | System range state and local bootstrap metadata. | Directory/control-plane state. |

This table is logical, not a promise of a particular column-family schema. Internal metadata must be versioned, checksummed where practical, and written through code paths that use the same byte ordering specification as [the key model](01-key-model-and-consistency.md).

A production layout needs independent disk-capacity accounting for Raft log, RocksDB WAL, SST files, snapshots/checkpoints, and temporary snapshot-install files. Letting any one consume the volume until RocksDB reports an opaque I/O failure turns a controlled unavailability event into recovery ambiguity.

> **Proposed/not-implemented C2 methodology — no backend selection:** [ADR 0013](../adr/0013-raft-log-backend-and-io-isolation.md) approves an evidence-driven comparison but intentionally selects neither a RocksDB-backed log nor a dedicated append-only backend or device layout. The comparison must evaluate append/hard-state durability, fsync, truncation, snapshot/restart recovery, hot-to-cold interference, control-path fairness, corruption handling, migration, and rollback using the resource/admission assumptions from ADR 0016. Neither candidate may be represented as the production backend, and production storage formats remain unfrozen pending evidence and a later explicit selection.

## Atomic apply boundary

For a committed Raft entry at index `i`, the state-machine apply operation is one synchronous RocksDB `WriteBatch` (or an equivalently crash-atomic primitive) containing:

- all user puts/deletes for the command;
- deterministic conditional/batch result; the proposed session/sequence ledger record or durable floor/tombstone; and any replicated idempotency-GC progress, all in the same atomic apply boundary;
- the range's `applied_index = i` and `applied_term`;
- any range-local lifecycle change caused by the entry; and
- any required durable response metadata.

The write uses WAL-enabled, synchronous durability settings appropriate to the declared hardware/filesystem contract. Only after it succeeds may the replica expose `i` as applied or return a leader success whose contract includes visible application. The Raft `commitIndex` may be persisted separately, but recovery must treat its durable value only as an upper bound: it must apply from `applied_index + 1` through the committed log before serving.

```mermaid
flowchart TD
    A[Committed Raft entry i] --> B[Decode and validate deterministic command]
    B --> C[Construct one RocksDB WriteBatch]
    C --> D{Synchronous durable write succeeds?}
    D -- yes --> E[Expose applied_index = i]
    E --> F[Serve reads / acknowledge leader result]
    D -- no --> G[Do not advance applied index]
    G --> H[Fail replica or retry under recovery policy]
```

This ordering is non-negotiable: persisting `applied_index=i` separately before the user state risks restart skipping a missing mutation; exposing a value before durable metadata risks replaying a conditional command with a different result. The write batch is range-local—V1 does not claim atomicity across ranges.

## Startup and recovery procedure

On process start, a node does **not** immediately serve the contents of RocksDB. For each local replica it:

1. opens RocksDB and verifies format version, comparator identity, checksums/manifests, and disk-health prerequisites;
2. loads durable Raft hard state, snapshot metadata, range descriptor/lifecycle state, and `applied_index` from one coherent metadata view;
3. validates that snapshot identity/bounds/configuration match the range ID and that `applied_index` is not ahead of the recovered state-machine marker;
4. restores the Raft log suffix after the snapshot, rejecting gaps, conflicting terms, or corruption rather than guessing;
5. replays committed entries from `applied_index + 1` through recovered `commitIndex` through the same atomic apply path;
6. contacts the current configuration, catches up/installs a snapshot if needed, and only then becomes eligible to serve according to its role and descriptor state.

A node with corrupt or missing Raft/storage state must be quarantined and re-added as a new learner; it must not rejoin as a voter based on operator assertion alone. If a quorum retains a valid log/snapshot, it is the authority for repair. If quorum durability is lost, the range is unavailable and restoration is an explicit disaster-recovery procedure, not an automatic local rollback.

```mermaid
sequenceDiagram
    participant N as Restarting node
    participant S as Local RocksDB / Raft store
    participant Q as Current Raft quorum

    N->>S: open and validate manifests + hard state
    N->>S: recover snapshot, log, applied index
    N->>S: replay committed suffix atomically
    N->>Q: RequestVote / AppendEntries catch-up
    alt consistent current member
        Q-->>N: log entries or snapshot
        N->>S: persist and apply
        N-->>Q: eligible replica
    else corrupt or stale beyond recovery policy
        N->>S: quarantine local replica
        N-->>Q: rejoin only as learner
    end
```

## Snapshot creation and installation

A snapshot is immutable, range-scoped, and described by a manifest containing at least: `range_id`, interval bounds, `lastIncludedIndex`, `lastIncludedTerm`, Raft configuration, descriptor generation/routing epoch, comparator/format versions, file list, byte sizes, and checksums.

Creation uses a RocksDB-consistent checkpoint/flush strategy that yields a state at a known applied index. The snapshot manifest is written and fsynced before it is advertised. Installation stages files in a separate directory, verifies every manifest field and checksum, durably installs/records the snapshot as a transaction-like transition, then updates Raft log truncation state. A crash may leave staging files, which recovery removes only after confirming they are not the committed manifest target.

Never install a snapshot by copying its files over a live RocksDB directory. Never delete the only valid local snapshot/log prefix until the successor manifest and durable install marker exist.

> **Proposed/not-implemented sealed backup contract:** a range acknowledges a backup seal only after it has fsynced an immutable range snapshot manifest and durably created a `BackupPin` for the manifest, checkpoint files, and required log prefix. The pin is referenced by the metadata backup operation and protects its artifacts through sealed/complete closure or safe abandonment cleanup; topology work must transfer/verify an equivalent artifact or defer deletion. Object uploads occur only after this local seal, and a complete manifest closes atomically only after independent verification of every listed object. A RocksDB filesystem copy is not by itself a distributed backup or proof of a consistent multi-range point-in-time restore.

## Operational safety and verification

Before claiming high availability, the implementation must test power-loss and process-kill injection around: Raft hard-state persistence, log append, commit advancement, each RocksDB write batch, snapshot manifest commit, snapshot install, log truncation, split fence, and both membership-config entries. Tests should assert the invariants in [system overview](00-system-overview.md), especially `applied_index`/state agreement and no service from uncommitted data.

Operationally, expose per-range durable and applied indices, commit-to-apply lag, leader term, voter/learner configuration, RocksDB/WAL errors, snapshot age, free-space watermarks, and recovery/quarantine reason. Disk-full, checksum failure, and I/O error are availability failures that must fence the affected replica rather than degrade it into serving stale data under a strong mode.
