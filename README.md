# Stoneforge

[![CI](https://github.com/DashBrains/stoneforge/actions/workflows/ci.yml/badge.svg)](https://github.com/DashBrains/stoneforge/actions/workflows/ci.yml)

Stoneforge is a distributed RocksDB. It keeps an ordered key-value store on three nodes and replicates every write with Raft. It aims to run as a server or as a library inside a JVM application.

> [!WARNING]
> Stoneforge is not ready for use. Three replicas work in a simulated cluster. The server accepts no requests yet. The library has no public way to start a node. See [current limits](#current-limits).

## What works today

- The store supports `get`, `scan` and an atomic `write` that can require keys to hold expected values.
- The cluster acknowledges a write after a majority of nodes has it on disk.
- Reads see every write acknowledged before the read started.
- A node that crashes or loses power recovers from its own disk and catches up with the others.
- The log stays short. A node that was offline too long to catch up from the log fetches the data from the leader.

The tests run three replicas in one process, cut their power, drop their messages and split their network. They then check that every answer the clients got is consistent with one correct order of operations.

## The API

```kotlin
interface KeyValueStore {
    fun get(key: Bytes): CompletableFuture<Bytes?>
    fun scan(scan: Scan): CompletableFuture<ScanPage>
    fun write(write: Write): CompletableFuture<WriteResult>
}
```

The interface also has `put` and `delete`, which call `write` with one item. SQL, tables and schemas are out of scope. They belong in databases built on top of Stoneforge.

## Current limits

| Limit | Reason |
| --- | --- |
| The server opens its database but serves no requests. | The network API is step 3 of the [roadmap](docs/roadmap.md). |
| A node can stay behind if the store is large and writes never slow down. | A node has to fetch all data between two snapshots. See the [design](docs/design.md#limits). |
| The member list is fixed when the cluster is created. | Replacing a node has no design yet. |
| All keys live in one range. | Splitting comes after the first three-node milestone. |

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
| `core` | The store API, Raft replication and RocksDB storage |
| `server` | The server process |
| `docs/design.md` | How it works |
| `docs/decisions.md` | Choices that are expensive to reverse, and why |
| `docs/roadmap.md` | What gets built next |
