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

`StoneforgeNode` is the host for real use. It opens the database, gives the replica one thread and the system clock, and connects it to the other nodes. Raft, all writes and all strong and best-effort reads run on that thread. An eventual read runs on the thread of its caller. The server process runs one `StoneforgeNode` and offers it to clients. An application can also run one inside its own process.

Every node accepts every call. `CallRouter` passes on what only the leader can do.

## Writes

1. The node that the caller asked sends the write to the leader, unless it leads itself.
2. The leader appends the write to its log and sends it to the followers.
3. Each node syncs its log to disk before it counts towards the majority.
4. Once a majority has the entry, each node applies it to its data. Each node checks conditions here, so every node reaches the same answer.
5. The leader answers the node that sent the write, and that node completes the caller's future.

A write is atomic. A node applies all mutations or none.

A node sends a write again only if the last attempt certainly had no effect. That is so if it knows no leader, if the message never left, or if the receiver answered that it did not log the write. It tries for eight seconds, which is long enough for a new leader to take over. If a write was sent and no answer came by then, its outcome is unknown.

Every request has a random ID, and only the first answer to it counts. The network can repeat an answer. By then the node may have sent the write again, or lead and have it in its own log, and a repeated refusal must not make it try once more.

A failed call completes with one of two errors.

| Error | Meaning |
| --- | --- |
| `Unavailable` | The node found no leader in time, or it stopped. The call had no effect. |
| `OutcomeUnknown` | The write may or may not take effect. Reading the keys does not settle it, because the write can still land later. |

## Reads

The node that the caller asked answers from its own data. The caller chooses how current that data must be.

- `STRONG` is the default. The node asks the leader up to which log entry it must have applied the log. The leader first confirms with a majority that it still leads. The node waits until it has applied that entry and then reads. The read therefore sees every write acknowledged before it started. etcd [names this level linearizable](https://etcd.io/docs/v3.5/op-guide/performance/).
- `BEST_EFFORT` tries the same for one second. If the node knows no leader, or the leader does not confirm in time, the node reads what it has. The answer does not say so.
- `EVENTUAL` reads what the node has and sends no message. etcd names this level serializable, and [Consul names it stale](https://developer.hashicorp.com/consul/api-docs/features/consistency).

All strong and best-effort reads that wait on a node share one question to the leader. A read uses only an answer to a question that the node asked after the read started, because an earlier answer can miss a write acknowledged in between. The node asks the next question when the last one is answered and more reads wait. It asks again if no answer comes within a second, if another node leads, or after a refusal. One lost message can therefore delay every read that waits at that moment by up to a second, and best-effort reads among them can fall back to older data.

Reads do not pass through Raft's log or its state machine. They go straight to RocksDB, which serves many threads at once. A node serves no read until its start has finished. It refuses reads with `Unavailable` once it begins to stop and after it failed to apply an entry. A read that RocksDB cannot serve also fails with `Unavailable`. Closing the database waits for the reads that still run.

A node holds only data that a majority has on disk, so even an outdated answer never shows a write that the cluster can still lose. Two `EVENTUAL` reads on two nodes can go back in time.

Every read that a later write depends on must be `STRONG`, such as a read in a transaction of a database on top of Stoneforge. The conditions of a write need no such care. Every node checks them when it applies the write.

One scan page is a consistent view of the store. Later pages can see newer writes.

## Storage

Each node has one RocksDB database with three column families.

| Column family | Contents |
| --- | --- |
| `default` | User keys and values, unchanged |
| `raft_log` | Log entries by index |
| `metadata` | Node identity, member list, term, vote, applied index and snapshot markers |

They share one write-ahead log. One sync covers all of them. The replica writes the last applied index in the same batch as the entry's data. After a restart, Raft replays its log. The replica skips every entry it already applied.

RocksDB locks its directory, so a second process cannot open the same data.

## Snapshots

By default, each node takes a snapshot every 50,000 log entries and deletes the older part of its log. The snapshot is a small marker. The applied data already holds everything the deleted entries did, and the sync that stores the marker makes that data durable too.

A node that was offline for too long may need log entries that the leader has deleted. It then fetches the leader's data.

1. The leader offers its snapshot. The node holds the offer back and asks the leader for data.
2. The leader pins its current data with a RocksDB snapshot. It sends that data in key order, about 1 MiB at a time. The node asks for each part. It asks again if no answer arrives.
3. The node writes the parts to a file in RocksDB's own format, syncs it and records durably that it has to install it.
4. The node deletes its old data, loads the file and moves its applied index forward. No read runs during this step. If it crashes during this step, it repeats the step when it restarts, before it answers any read.

The leader's data is usually newer than the snapshot it offered. The node then skips the log entries that the data already holds.

If the leader stops answering, the node deletes the file and starts over with the next offer.

## Network

Each node listens on its member address for the other nodes. A server also listens on a client address. Both speak gRPC without authentication or encryption.

### Between nodes

A node opens one stream to each other node and sends all its messages there. It drops a message if the connection is down or if 16 MiB already wait to be sent. Raft, the data transfer and strong reads repeat what gets no answer. A write that another node passes on is never repeated, because the leader would apply it twice. A node that restarts gets messages again after about a second. A busy node takes the next message only after it handled the last one, so messages wait at the sender.

A node refuses messages that name another receiver or an unknown sender. A wrong address in the settings then shows up in the log.

A message can have up to 16 MiB. Three limits keep every message below that.

- A write can hold up to 4 MiB.
- A batch of log entries, a part of a data transfer and a scan page each end with the entry that brings them to 1 MiB.
- Each entry counts for 32 bytes more than its key and value, so many tiny entries also reach the limit.

### Between clients and servers

`RemoteStore` keeps one connection to each server and asks the server that answered last. It moves on to the next one if that server cannot answer.

The client repeats a call only if it had no effect. It sends a request only over an open connection, so a server that is down does not leave a write in doubt. If the connection breaks before the answer arrives, the client repeats a read. A write fails with `OutcomeUnknown` instead. The client stops after 10 seconds, unless the application sets another timeout. A call that had no effect then fails with `Unavailable`. A timeout below eight seconds can leave a write in doubt during an outage, because the server is still looking for a leader when the client stops waiting.

Reads of single keys share requests. If a connection has no read on its way, the client sends the next one at once. Reads that arrive before the answer wait and then leave together, up to 1,024 keys and 4 MiB of keys. Each kind of read has its own queue. `getMany`, writes and scans never wait. A read with less time left than one full attempt also leaves at once and alone.

The server ends an answer early at about 1 MiB. The client then asks for the other values in several requests at once. Each has as many keys as the answer had values.

One attempt of a read, including its time in the queue, gets a third of the timeout or 2.5 seconds, whichever is longer. A server that does not answer therefore holds up no read longer than that. The 2.5 seconds are enough for a best-effort read that waits for another one, when each takes a second because no leader answers. With a timeout below 2.5 seconds, reads do not share requests, and many clients get fewer reads per second.

Servers and clients must run the same version.

## Failures

- Another node takes over three to six seconds after the leader disappears. Calls on the other nodes wait for it. A write already sent to the old leader fails with `OutcomeUnknown` after eight seconds.
- If a node's storage fails, its server process exits with code 1. A supervisor can start it again.
- A node that loses power keeps everything it synced. It asks the others for the rest.
- With one of three nodes down, the other two continue. With two down, writes and strong reads fail. The last node still answers `BEST_EFFORT` and `EVENTUAL` reads.
- A node that cannot apply a committed entry stops itself. Continuing would let its data differ from the others.
- A node refuses to start if its data belongs to another node ID or member list.

## Limits

- A node must finish fetching data before the leader takes its next snapshot. Otherwise it starts over. A large store under constant heavy writes can therefore keep a node behind.
- Each node also holds the log entries since its last snapshot in memory.
- The member list is fixed when the cluster is created.
- All keys are in one range with one Raft group.

## How it is tested

`ClusterSimulationTest` runs three or five replicas on real RocksDB files with simulated time and network. Each seed produces one repeatable run. Clients read and write a few keys on random nodes while nodes lose power and the network splits, and drops, repeats or delays messages. To simulate power loss, the test copies the database files without unsynced bytes.

The test checks that the recorded writes and strong reads are linearizable. One order of operations must explain every answer. A read of several keys counts as one read for each key, because its values can come from different moments. Best-effort reads must pass the same check once the faults are over. Before that, they and eventual reads must be answered in time and show data that some node held. The test also checks that replicas hold the same data whenever they reach the same log entry.

The simulated cluster takes a snapshot every 20 entries and sends one key per message. Nodes therefore fetch data often. Other writes land while they do.

`ProcessClusterTest` runs three nodes in separate processes with real clocks and connections. It ends them with SIGKILL, one at a time or all together, stops the leader with SIGTERM and freezes the leader with SIGSTOP while clients read and write. The test fails if no other node takes over from the frozen leader, or if a process stops by itself. The same check then decides whether the answers are linearizable. A killed process does not lose what it handed to the operating system, so this test says nothing about power loss.

Two subclasses run this test. In `ServerClusterTest` the processes are servers, and the clients connect over the network. In `EmbeddedClusterTest` they are applications with a node inside, and each application calls its own node. A killed application takes its running calls with it. Each process therefore records its calls in a file before it sends them.

Only `EmbeddedClusterTest` calls a leader directly after it was frozen. The clients of a server move on to another one before that.

The simulation does not reliably catch every storage bug. It never cuts the power between two syncs of one Raft task. Separate tests cover an unsynced vote, an entry applied twice, a sync that never reaches the disk and a power loss while received data is installed.

It also rarely reaches the moment when a replaced leader still believes that it leads. `AnyNodeTest` creates that moment and checks that neither the old leader nor its last follower answers a strong read. The same test covers a read that starts while an older answer from the leader is on its way, which 20 seeds of the simulation did not catch.

The simulation runs on one thread. `ConcurrentReadsTest` therefore uses real threads to read while entries are applied, while all data is replaced and while the database closes.
