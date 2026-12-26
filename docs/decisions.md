# Decisions

Each entry records a choice that would be expensive to reverse.

## 1. MicroRaft instead of Apache Ratis

Stoneforge uses MicroRaft 0.9. MicroRaft lets Stoneforge supply the storage, network, clock, randomness and executor. That allows one RocksDB write-ahead log per node and repeatable cluster simulation.

Ratis 3.3.1 manages its own log files and timers, so neither would be possible without changing Ratis.

MicroRaft has three costs. It is a smaller project, it passes snapshots through memory, and Stoneforge owns the log storage and network code. Decision 7 avoids the second cost.

## 2. One RocksDB database per node

The Raft log and user data share one database and one write-ahead log. The replica applies an entry and marks it applied in one atomic write. One sync covers both.

Separate databases would need a recovery protocol to agree on what was applied.

## 3. Syncs are explicit

RocksDB runs with manual write-ahead log flushing. Writes stay in process memory until Raft asks for a sync. This produces one sync per batch of log entries. It also lets tests model a power loss, as long as a test leaves less than 1 MiB unsynced.

## 4. RocksDB's own directory lock

Earlier code used a custom lock file. A failed second open in the same process released the first owner's lock, which let another process open the data. RocksDB already locks its directory, so Stoneforge removed the custom lock.

## 5. Protocol Buffers for stored records

Stoneforge stores log entries and metadata as Protocol Buffers messages defined in `core/src/main/proto/raft_storage.proto`. Adding fields does not break existing data.

## 6. Atomic writes stop at one range

A write is atomic across all keys today because there is one range. When ranges can split, a write will have to stay within one range. Databases built on Stoneforge provide wider transactions.

## 7. Send live data instead of stored snapshots

A Raft snapshot in Stoneforge is a marker. A node that needs the data streams it from the leader's live database. CockroachDB and TiKV also create this data only when a node needs it.

A stored copy for every snapshot would cost disk space on every node, and most copies would never be used. RocksDB can export its files cheaply as hard links. Its Java API cannot import them on another machine.

The cost is a transfer protocol next to MicroRaft's own messages.
