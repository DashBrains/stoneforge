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
| `metadata` | Node identity, member list, term, vote, applied index and snapshot markers |

They share one write-ahead log, so one sync covers all of them. The replica writes the last applied index in the same batch as the entry's data. After a restart, Raft replays its log and the replica skips every entry it has already applied.

RocksDB locks its directory, so a second process cannot open the same data.

## Snapshots

Every 50,000 log entries, each node takes a snapshot and deletes the older part of its log. The snapshot is a small marker. The applied data already holds everything the deleted entries did, and the sync that stores the marker makes that data durable too.

A node that was offline for too long may need log entries that the leader has deleted. It then fetches the leader's data.

1. The leader offers its snapshot. The node holds the offer back and asks the leader for data.
2. The leader pins its current data with a RocksDB snapshot and sends it in key order, about 1 MiB at a time. The node asks for each part. It asks again if no answer arrives.
3. The node writes the parts to a file in RocksDB's own format, syncs it and records durably that it has to install it.
4. The node deletes its old data, loads the file and moves its applied index forward. If it crashes during this step, it repeats the step when it restarts.

The leader's data is usually newer than the snapshot it offered. The node then skips the log entries that the data already holds.

If the leader stops answering, the node deletes the file and starts over with the next offer.

## Failures

- A node that loses power keeps everything it synced. It asks the others for the rest.
- With one of three nodes down, the other two continue. With two down, reads and writes stop.
- A node that cannot apply a committed entry stops itself. Continuing would let its data differ from the others.
- A node refuses to start if its data belongs to another node ID or member list.

## Limits

- A node must finish fetching data before the leader takes its next snapshot. Otherwise it starts over, so a large store under constant heavy writes can keep a node behind.
- Each node also holds the log entries since its last snapshot in memory.
- The member list is fixed when the cluster is created.
- All keys are in one range with one Raft group.

## How it is tested

`ClusterSimulationTest` runs three or five replicas on real RocksDB files with simulated time and network. Each seed produces one repeatable run. Clients read and write a few keys while nodes lose power and the network splits, and drops, repeats or delays messages. To simulate power loss, the test copies the database files without unsynced bytes.

The test checks that the recorded calls are linearizable. One order of operations must explain every answer. The test also checks that replicas hold the same data whenever they reach the same log entry.

The simulated cluster takes a snapshot every 20 entries and sends one key per message. Nodes therefore fetch data often. Other writes land while they do.

The simulation does not reliably catch every storage bug. It never cuts the power between two syncs of one Raft task. Separate tests cover an unsynced vote, an entry applied twice, a sync that never reaches the disk and a power loss while received data is installed.
