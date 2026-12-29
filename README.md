# Stoneforge

[![CI](https://github.com/DashBrains/stoneforge/actions/workflows/ci.yml/badge.svg)](https://github.com/DashBrains/stoneforge/actions/workflows/ci.yml)

Stoneforge is a distributed RocksDB. It keeps an ordered key-value store on three or more nodes and replicates every write with Raft. It runs as a server or as a library inside a JVM application.

> [!WARNING]
> Stoneforge is not ready for use. Three servers work together and survive killed processes. They have no authentication or encryption. Run them only on a network you trust. See [current limits](#current-limits).

## What works today

- The store supports `get`, `getMany`, `scan` and an atomic `write` that can require keys to hold expected values.
- The cluster acknowledges a write after a majority of the nodes that keep its range has it on disk.
- A cluster divides its keys into ranges, each with its own leader, and can split a range while it runs. See [ranges](#ranges).
- A cluster can have more nodes than copies. Three nodes keep each range by default, see [copies](#copies).
- Every node accepts every read, write and split, also for ranges that it does not hold.
- By default, a read sees every write acknowledged before the read started. A read can ask for less, see [read consistency](#read-consistency).
- A node that crashes or loses power recovers from its own disk and catches up with the others.
- Each range keeps its log short. A node that was offline too long to catch up from the log of a range fetches the data of that range from another node.
- An empty node with a new ID can take the place of a dead one while reads and writes continue. See [remove a server](#remove-a-server).

The tests run three or five nodes in one process, cut their power, drop their messages and partition their network while clients read, write and split ranges. Another test runs the nodes in separate processes and stops, kills or freezes them while clients do the same. It runs with three servers, with five servers that keep three copies, and with three applications that have a node inside. All these tests check that the writes and strong reads of the clients fit one correct order of operations.

## The API

```kotlin
interface KeyValueStore {
    fun get(key: Bytes, consistency: Consistency = Consistency.STRONG): CompletableFuture<Bytes?>
    fun getMany(keys: List<Bytes>, consistency: Consistency = Consistency.STRONG): CompletableFuture<List<Bytes?>>
    fun scan(scan: Scan, consistency: Consistency = Consistency.STRONG): CompletableFuture<ScanPage>
    fun write(write: Write): CompletableFuture<WriteResult>
    fun split(key: Bytes): CompletableFuture<Unit>
}
```

`StoneforgeNode` implements it inside a JVM process that is itself a node of the cluster. `RemoteStore` in the `client` module implements it for clients of a server. It moves on to another server when one cannot answer. It repeats calls that had no effect, and splits in any case.

`getMany` returns the values of the first keys and always at least one. An answer ends early at about 1 MiB of values, or before a key whose range does not answer. An answer from a `RemoteStore` also ends at 1,024 keys or 4 MiB of keys. The values can come from different moments. `RemoteStore` already sends single `get` calls that wait for the same server together, so most applications need no change.

The interface also has `put` and `delete`, which call `write` with one item. SQL, tables and schemas are out of scope. They belong in databases built on top of Stoneforge.

### Read consistency

| Consistency | What the read sees | When no leader answers |
| --- | --- | --- |
| `STRONG` (default) | Every write acknowledged before the read started | Fails with `Unavailable` after about eight seconds, or after the timeout of a `RemoteStore` |
| `BEST_EFFORT` | The same, if the leader confirms it and this node catches up within about a second | Answers from the data of one node, which can be outdated |
| `EVENTUAL` | The data of one node, which can be outdated | Makes no difference |

A node answers an `EVENTUAL` read from its own data without any message if it holds the range. Otherwise it needs one message to a node that does, and one back. With five nodes and three copies, two of five nodes lack each range. If all nodes that hold the range are down, every read fails with `Unavailable`.

The answer to a `BEST_EFFORT` read does not say whether it can be outdated. No kind of read returns a write that the cluster can still lose.

The conditions of a write are always checked against the latest data, whatever the caller read with. Stoneforge has no transactions beyond one write. A database that builds them on top must use `STRONG` for every read in a transaction.

### Ranges

The setting `split.keys` of a server, or `NodeOptions.splitKeys` in an application, defines the first ranges. Without it, one range holds all keys. Each range has its own leader, and the nodes share the ranges out so that each leads about as many as the others.

Call `split(key)` on any node or through `RemoteStore` to split a range while the cluster runs. The new range starts at `key`. If a range already starts there, the call succeeds and changes nothing, so you can repeat it safely. By default, only callers split ranges. Ranges cannot be merged.

All keys of a write must lie in one range, also those of its conditions. Otherwise the write fails with `StoreException.CrossesRanges` and has no effect. That also happens after a split between keys that you write together, so choose the split key with care.

A range can also split by itself once it grows too large. Set `split.auto.max.bytes` on every server, or `NodeOptions.autoSplit` in every application. By default, such a split can fall between any two keys. If you write several keys together, also set a rule that keeps them in one range, either a prefix length or a delimiter. With the delimiter `/`, for example, all keys that start with `user1/` stay together. Use the same settings on every node. The first split keys and calls of `split` do not follow this rule.

A `scan` page ends with its range and can be empty. Continue from `nextKey` until it is `null`.

### Copies

The setting `copies` of a server, or `NodeOptions.copies` in an application, says how many nodes keep each range. The number must be odd, and three is the default. Three copies survive the loss of one of their nodes, five the loss of two. It applies when the cluster is created and never changes. If the cluster starts with fewer nodes than copies, every node keeps everything.

The nodes that create the cluster share out the first ranges. With five nodes and three copies, each range lies on three of the five. Later, the cluster moves ranges by itself until each node has about the same amount of data. A node that joins therefore gets data within a few seconds if all other nodes are up. Only whole ranges move, so set `split.keys` or let ranges split by themselves. With a single range, all data stays on three nodes.

If a node is out of reach for 30 minutes, the cluster copies its ranges to other nodes. With as many nodes as copies there is no other node, so the ranges wait until one joins. Change the time with `lost.node.minutes` or `NodeOptions.replaceLostNodesAfter`.

A cluster of five nodes also keeps three copies unless you set another number. Set `copies` to 5 if the data must survive the loss of any two nodes.

## Current limits

| Limit | Reason |
| --- | --- |
| Anyone who can reach a node can read and change all data. | Authentication and encryption have no design yet. |
| One write can hold up to 4 MiB. | Nodes send each other every write in one message. |
| A node can stay behind if the store is large and writes never slow down. | A node has to fetch all data between two snapshots. See the [design](docs/design.md#limits). |
| A removal waits while a range has no leader or lacks a copy. If too few servers run, start another one. | The cluster has to confirm that every range has given up the server and is complete. See [removing a node](docs/design.md#removing-a-node). |
| The cluster evens out the amount of data, not the work. A node with ranges that are used a lot stays busy. | The nodes do not measure yet how much work a range causes. |
| A server that joined later can only move to a new address while a majority of the servers that keep the list of servers answers without it. To move one that created the cluster, change its `member` line on every server that did. | The cluster has to store the new address, and it cannot reach the server before that. |
| Before you store data, start all nodes of a new cluster together until they have reached each other. | A node refuses one that lost its data only if the cluster has registered it or the two have met. Otherwise a node that lost its data and one that never ran could accept writes without the stored data, while the third is down. |
| Nodes and clients must all run the same version. | Rolling upgrades have no design yet. |
| Ranges cannot be merged. If old keys are deleted and new ones always sort after them, automatic splits leave more and more empty ranges behind. | Merging has no design yet. |
| A node refuses a data directory from an earlier version. Start with an empty one. | There is no migration between storage formats. |

## Run three servers

Build the server:

```sh
./gradlew :server:installDist
```

Write one file per node, for example `n1.properties`. Change `node.id`, `data.dir` and `client.address` for each node. Keep the `member` lines the same.

```properties
node.id=n1
data.dir=data/n1
client.address=127.0.0.1:7101
member.n1=127.0.0.1:7201
member.n2=127.0.0.1:7202
member.n3=127.0.0.1:7203
```

Start each node in its own terminal, and all three before you store data:

```sh
server/build/install/server/bin/server n1.properties
```

| Key | Meaning |
| --- | --- |
| `node.id` | The name of this node. It must be one of the members. |
| `data.dir` | Where this node keeps its data. |
| `client.address` | Where this node serves clients. |
| `member.<id>` | Where the node `<id>` listens for other nodes. Every server that creates the cluster lists all of them, and keeps that list after a replacement. A server that joins later lists only itself. |
| `copies` | How many servers keep each range. An odd number, 3 by default. Every server that creates the cluster needs the same number. Never change it. |
| `join.address` | Only for a server that joins an existing cluster. The member address of any running server, which adds the new one to the cluster at its first start. That needs a majority of the servers that keep the list of the servers. The new server gets the first split keys and the number of copies from there, so set neither `split.keys` nor `copies`. |
| `admin.address` | Where this server accepts `remove-node`. The admin listener is off by default. Anyone who can reach it can remove servers. Use localhost or a private network. |
| `lost.node.minutes` | How many minutes a server can be out of reach before the others copy its ranges to other servers. A whole number of at least 1, 30 by default. A server that comes back later gets data again. Use the same number on every server. Choose a longer time than a restart takes. |
| `split.keys` | The keys at which the first ranges are cut, in ascending order and separated by commas. Each is ASCII text, or hex after `0x`. Every node that creates the cluster needs the same keys. Never change them, also not after a later split. Without this setting, the cluster starts with one range. |
| `split.auto.max.bytes` | Splits a range once its keys and values take more bytes than this. A node checks a range only when it takes more than that in memory and in files. The files are compressed, so a range with repetitive data can first hold several times as much. Without this setting, only callers split ranges. With it, set a smaller `snapshot.entries`, because every new range keeps its own log entries in memory. |
| `split.auto.prefix.bytes` | Keeps keys together that start with the same bytes, as many as this number says. A shorter key stands alone. |
| `split.auto.delimiter` | Keeps keys together that are the same up to and including the first delimiter. A key without one stands alone. The delimiter is ASCII text, or hex after `0x`. Write a space at its start or end as hex. Set this or `split.auto.prefix.bytes`, not both. |
| `snapshot.entries` | How many log entries each range collects before it shortens its log. The default is 50,000. The node also keeps them in memory, so set a smaller number when there are many ranges. |

Connect from Kotlin with the client addresses of the nodes. One is enough, but with more the client can move on when a server is down:

```kotlin
val servers = mapOf(
    "n1" to InetSocketAddress("127.0.0.1", 7101),
    "n2" to InetSocketAddress("127.0.0.1", 7102),
    "n3" to InetSocketAddress("127.0.0.1", 7103),
)
RemoteStore(servers).use { store ->
    store.put(Bytes.ofUtf8("key"), Bytes.ofUtf8("value")).join()
}
```

## Remove a server

Run `remove-node` on a running server's admin address to take another server out of the cluster for good. A cluster needs at least as many other active servers as it has copies per range. If you are replacing a dead server, give the new server an empty data directory and an ID that the cluster has never used.

In this example `n1` is dead and `n2` has `admin.address=127.0.0.1:7302`. A server reads that setting when it starts. Create `n4.properties` for the new server. Set `join.address` to a running member's address and copy any other settings you need, such as `split.auto.max.bytes`.

```properties
node.id=n4
data.dir=data/n4
client.address=127.0.0.1:7104
member.n4=127.0.0.1:7204
join.address=127.0.0.1:7202
```

Start the new server. It joins the cluster and serves clients at once, because it passes on every call for data that it does not hold. Then call `remove-node` with the admin address and the ID to remove.

```sh
server/build/install/server/bin/server n4.properties
server/build/install/server/bin/server remove-node 127.0.0.1:7302 n1
```

The command reports changes in progress and ends with `Removal complete.` It exits with 0 once the server is removed, 1 if the removal was refused or could not be confirmed, and 2 for wrong arguments.

Once the cluster has accepted the request, it goes on also if the command stops early or the server that runs it goes down. It cannot be taken back. Run the same command again on any other server with an admin address to see the progress. You can remove several servers at once if enough others remain.

Reads and writes go on during a removal. While a range lacks a copy, it cannot lose another server. The command ends only when every range has all its copies again.

A healthy server stops when it learns it was removed. A removed server that starts again learns the same thing and exits with code 1. To reuse the machine, give it an empty data directory and a new ID.

Leave the other servers' `member` lines as they are. They name the servers that created the cluster. Add the new server's client address to your clients.

If the address of a server that created the cluster changes, change its `member` line on every server. If a server that joined later moves, change only its own `member` line and restart it. It tells the others.

## Measure a cluster

The `benchmark` module holds a tool that puts load on a running cluster. It prints a Markdown table with the throughput, latencies and failed calls of each workload and number of clients.

> [!WARNING]
> The tool overwrites data. It uses the keys `0` to `keys - 1`, each as an 8-byte integer, and writes random values to them. Run it only on a cluster whose data you do not need.

Build the tool and run it against the three servers above:

```sh
./gradlew :benchmark:installDist
benchmark/build/install/benchmark/bin/benchmark workloads=write,read-strong seconds=5
```

| Option | Default | Meaning |
| --- | --- | --- |
| `servers` | `127.0.0.1:7101`, `:7102` and `:7103` | The client addresses, as `host:port` separated by commas. |
| `workloads` | all | Any of `write`, `write-batch`, `read-strong`, `read-best-effort`, `read-eventual` and `scan-strong`. `write-batch` writes random keys, so it needs a cluster with one range. |
| `clients` | `1,100,1000` | How many clients call at the same time. The tool runs every workload once for each number. |
| `connections` | `12` | How many `RemoteStore` instances the clients share. Each one uses a single server. |
| `keys` | `100000` | How many keys the calls choose from. |
| `value.bytes` | `256` | The size of each value. |
| `batch` | `100` | How many keys one `write-batch` call writes. |
| `scan.limit` | `100` | How many entries one `scan-strong` call asks for. |
| `warmup.seconds` | `3` | How long each run lasts before the tool starts to measure. |
| `seconds` | `10` | How long the tool measures each run. |
| `fill` | `true` | Writes every key once before the first run. The write workloads change data even with `false`. |

## Run a node inside an application

Each of the three applications starts one node. Give all three the same members and the same first split keys, if any. Start all of them once before you store data.

```kotlin
val members = mapOf(
    "n1" to InetSocketAddress("127.0.0.1", 7201),
    "n2" to InetSocketAddress("127.0.0.1", 7202),
    "n3" to InetSocketAddress("127.0.0.1", 7203),
)
val node = StoneforgeNode.start(NodeOptions("n1", members, Path.of("data/n1")))

node.put(Bytes.ofUtf8("key"), Bytes.ofUtf8("value")).whenComplete { result, failure ->
    // Works on every node. The node passes the write to the leader.
}
```

Each range gets a leader within a few seconds after a majority of its nodes has started. A write, a split or a strong read waits up to eight seconds for a leader and then fails with `Unavailable`. Such a call had no effect, so the application can repeat it. A write whose answer got lost fails with `OutcomeUnknown`. It may or may not take effect. If the connection that carried the write breaks, the node typically reports the unknown outcome after about half a second. A split can fail the same way, and repeating it is harmless.

Close the node before the application ends. A node that is killed instead recovers on its next start. If `node.stopped` completes and you did not close the node, its storage failed or it no longer belongs to the cluster. The log says which. After a storage failure, close the node and start it again. A node that no longer belongs to the cluster was removed or lost its data, and stops again under the same ID. Do not call `close` in a callback of the node, because the node cannot wait for its own thread.

To replace a dead node, start one with a new ID and the address of a running member. It joins the cluster and passes on every call for data that it does not hold. Then call `removeNode` on any other running node:

```kotlin
val address = InetSocketAddress("127.0.0.1", 7204)
val seed = InetSocketAddress("127.0.0.1", 7202)
StoneforgeNode.start(NodeOptions("n4", mapOf("n4" to address), Path.of("data/n4"), joinThrough = seed))

// In the application that runs n2 or n3
node.removeNode("n1") { progress -> println(progress) }
```

The call returns a `CompletableFuture` that completes when the node is removed. Cancelling it ends your wait. The cluster continues once it has recorded the request. The same [removal rules](#remove-a-server) apply to library callers.

## Build and test

You need JDK 25, or a JDK that can run Gradle 9.2 and find a JDK 25 toolchain.

```sh
./gradlew build
```

Check more simulated histories, or replay one that failed:

```sh
./gradlew :core:test --tests '*ClusterSimulationTest' -Pstoneforge.simulation.seeds=100
./gradlew :core:test --tests '*ClusterSimulationTest' -Pstoneforge.simulation.firstSeed=19 -Pstoneforge.simulation.seeds=1
```

## Repository layout

| Path | Contents |
| --- | --- |
| `core` | The store API, Raft replication, RocksDB storage and the traffic between nodes |
| `client` | The client for remote servers and its network protocol |
| `server` | The server process |
| `benchmark` | The tool that measures a running cluster |
| `microraft` | The source of MicroRaft 0.9 with two fixes, under its own license |
| `docs/design.md` | How it works |
| `docs/decisions.md` | Choices that are expensive to reverse, and why |
| `docs/benchmarks.md` | Speed measurements and a comparison with etcd, TiKV and FoundationDB |
| `docs/roadmap.md` | What gets built next |
