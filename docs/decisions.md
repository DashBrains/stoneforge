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

Earlier code used a custom lock file. A failed second open in the same process released the first owner's lock. Another process could then open the same data. RocksDB already locks its directory, so Stoneforge removed the custom lock.

## 5. Protocol Buffers for stored records

Stoneforge stores log entries and metadata as Protocol Buffers messages defined in `core/src/main/proto/raft_storage.proto`. Adding fields does not break existing data.

## 6. Atomic writes stop at one range

A write is atomic across all keys today because there is one range. When ranges can split, a write will have to stay within one range. Databases built on Stoneforge provide wider transactions.

## 7. Send live data instead of stored snapshots

A Raft snapshot in Stoneforge is a marker. A node that needs the data streams it from the leader's live database. CockroachDB and TiKV also create this data only when a node needs it.

A stored copy for every snapshot would cost disk space on every node, and most copies would never be used. RocksDB can export its files cheaply as hard links. Its Java API cannot import them on another machine.

The cost is a transfer protocol next to MicroRaft's own messages.

## 8. gRPC between nodes and for clients

Nodes and clients talk over gRPC. TiKV and CockroachDB also use it for both. Clients in other languages can use the same `store.proto`.

The network code between nodes is in `core`, because a node inside another application needs it as well. The `server` module adds only its settings and the service for clients.

A server's own failures travel inside a normal gRPC answer. The client treats every gRPC error on a write as an unknown outcome, because the write may have arrived.

The cost is about 10 MB of libraries for every application that embeds a node. The client also depends on `core` and therefore on RocksDB. Splitting out the shared types would remove that.

## 9. Nodes pass calls on, clients do not look for the leader

A caller can use any node. The node passes a write to the leader. For a strong read it only asks the leader how current it has to be, and then reads its own data. etcd [passes both on in the same way](https://github.com/etcd-io/raft/blob/main/raft.go).

The alternative was to name the leader in an error and let every caller follow it. An application with a node inside cannot do that, because it has no connection to the other nodes. Every client in another language would also need that logic.

The cost is one more message each way for most calls. A client that always asks the leader would save it.

## 10. Three kinds of reads, strong by default

A read is `STRONG`, `BEST_EFFORT` or `EVENTUAL`. [Consul](https://developer.hashicorp.com/consul/api-docs/features/consistency) also offers a strong read and one that can be outdated. No common name exists for the one in between, and products give "best effort" different meanings. Here it means a strong read that falls back to the node's own data when the leader does not confirm it within a second.

The answer does not say whether it fell back. A caller who needs to know can send a strong read, and an eventual one if that fails.

Strong is the default, because outdated data in a read before a write leads to lost updates. Transactions built on Stoneforge must use it for the same reason.

## 11. Reads share their work

All strong reads that wait on a node share one question to the leader. etcd [does the same](https://github.com/etcd-io/etcd/blob/v3.6.18/server/etcdserver/v3_server.go). A read joins only a question that has not been sent yet, because an older answer could miss a write that was acknowledged before the read started.

A node reads RocksDB on many threads through one open database. A pool of read-only instances was the alternative. RocksDB is safe to read from many threads, and a read-only instance does not see later writes.

A client sends one request with reads of the same consistency to each server at a time. Reads that arrive meanwhile leave together in the next one. gRPC spends far more time on a message than RocksDB spends on a read. The cost is that one lost message delays every read in it.
