# Stoneforge

[![CI](https://github.com/DashBrains/stoneforge/actions/workflows/ci.yml/badge.svg)](https://github.com/DashBrains/stoneforge/actions/workflows/ci.yml)

Stoneforge is a distributed RocksDB. It keeps an ordered key-value store on three nodes and replicates every write with Raft. It aims to run as a server or as a library inside a JVM application.

> [!WARNING]
> Stoneforge is not ready for use. Three servers work together and survive killed processes. They have no authentication or encryption. Run them only on a network you trust. See [current limits](#current-limits).

## What works today

- The store supports `get`, `scan` and an atomic `write` that can require keys to hold expected values.
- The cluster acknowledges a write after a majority of nodes has it on disk.
- Reads see every write acknowledged before the read started.
- A node that crashes or loses power recovers from its own disk and catches up with the others.
- The log stays short. A node that was offline too long to catch up from the log fetches the data from the leader.

The tests run three replicas in one process, cut their power, drop their messages and split their network. Another test runs three server processes and kills or freezes them while clients use them. Both tests check that all answers to the clients fit one correct order of operations.

## The API

```kotlin
interface KeyValueStore {
    fun get(key: Bytes): CompletableFuture<Bytes?>
    fun scan(scan: Scan): CompletableFuture<ScanPage>
    fun write(write: Write): CompletableFuture<WriteResult>
}
```

`StoneforgeNode` implements it inside a JVM process that is itself a node of the cluster. `RemoteStore` in the `client` module implements it for clients of a server. It finds the leader and repeats calls that had no effect.

The interface also has `put` and `delete`, which call `write` with one item. SQL, tables and schemas are out of scope. They belong in databases built on top of Stoneforge.

## Current limits

| Limit | Reason |
| --- | --- |
| Anyone who can reach a node can read and change all data. | Authentication and encryption have no design yet. |
| The tests cover library mode less fully than server mode. | Step 4 of the [roadmap](docs/roadmap.md) adds those tests. |
| One write can hold up to 4 MiB. | Nodes send each other every write in one message. |
| A node can stay behind if the store is large and writes never slow down. | A node has to fetch all data between two snapshots. See the [design](docs/design.md#limits). |
| The member list is fixed when the cluster is created. | Replacing a node has no design yet. |
| All keys live in one range. | Splitting comes after the first three-node milestone. |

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

Start each node in its own terminal:

```sh
server/build/install/server/bin/server n1.properties
```

| Key | Meaning |
| --- | --- |
| `node.id` | The name of this node. It must be one of the members. |
| `data.dir` | Where this node keeps its data. |
| `client.address` | Where this node serves clients. |
| `member.<id>` | Where the node `<id>` listens for other nodes. |
| `snapshot.entries` | How many log entries a node collects before it shortens its log. The default is 50,000. The node also keeps them in memory. |

Connect from Kotlin with the client address of every node:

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
| `docs/design.md` | How it works |
| `docs/decisions.md` | Choices that are expensive to reverse, and why |
| `docs/roadmap.md` | What gets built next |
