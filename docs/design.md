# Design

This page describes what the code does today. The [roadmap](roadmap.md) lists what comes next.

## Overview

Each node runs one `Replica` that pairs a MicroRaft node with a RocksDB database. The MicroRaft node agrees with the other nodes on an ordered log of writes. RocksDB stores that log and the resulting data.

```text
KeyValueStore (get, scan, write)
        |
     Replica ------- messages ------- other replicas
        |
  +-----+----------------+
  | Raft log             | applied data
  | RocksRaftStore       | AppliedState
  +-----+----------------+
        |
   NodeDatabase (one RocksDB per node)
```

`Replica` starts no threads and reads no clock. Its host supplies the executor, transport, clock and randomness. The tests use this to run a whole cluster on one thread with simulated time.

## Writes

1. The leader appends the write to its log and sends it to the followers.
2. Each node syncs its log to disk before it counts towards the majority.
3. Once a majority has the entry, each node applies it to its data. Each node checks conditions here, so every node reaches the same answer.
4. The leader completes the caller's future.

A write is atomic. A node applies all mutations or none.

A failed call completes with one of three errors.

| Error | Meaning |
| --- | --- |
| `NotLeader` | This node is not the leader. The call had no effect. |
| `Unavailable` | The node could not serve the call. The call had no effect. |
| `OutcomeUnknown` | The write may or may not take effect. Reading the keys does not settle it, because the write can still land later. |

## Reads

The leader confirms with a majority that it still leads before it answers. A read therefore sees every write acknowledged before it started. One scan page is a consistent view of the store. Later pages can see newer writes.

## Storage

Each node has one RocksDB database with three column families.

| Column family | Contents |
| --- | --- |
| `default` | User keys and values, unchanged |
| `raft_log` | Log entries by index |
| `metadata` | Node identity, member list, term, vote and applied index |

They share one write-ahead log, so one sync covers all of them. The replica writes the last applied index in the same batch as the entry's data. After a restart, Raft replays its log and the replica skips every entry it has already applied.

RocksDB locks its directory, so a second process cannot open the same data.

## Failures

- A node that loses power keeps everything it synced. It asks the others for the rest.
- With one of three nodes down, the other two continue. With two down, reads and writes stop.
- A node that cannot apply a committed entry stops itself. Continuing would let its data differ from the others.
- A node refuses to start if its data belongs to another node ID or member list.

## Limits

- Nothing shortens the log without snapshots. MicroRaft takes a snapshot after 50,000 entries by default. The replica does not support snapshots yet, so every node stops when the log reaches 50,000 entries. Each write is one entry, and so is each leader change.
- The member list is fixed when the cluster is created.
- All keys are in one range with one Raft group.

## How it is tested

`ClusterSimulationTest` runs three or five replicas on real RocksDB files with simulated time and network. Each seed produces one repeatable run. Clients read and write a few keys while nodes lose power and the network splits, and drops, repeats or delays messages. To simulate power loss, the test copies the database files without unsynced bytes.

The test checks that the recorded calls are linearizable. One order of operations must explain every answer. The test also checks that the replicas end with the same data.

The simulation does not reliably catch every storage bug. It never cuts the power between two syncs of one Raft task. Separate tests cover an unsynced vote, an entry applied twice and a sync that never reaches the disk.
