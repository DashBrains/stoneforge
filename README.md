# Stoneforge

[![CI](https://github.com/DashBrains/stoneforge/actions/workflows/ci.yml/badge.svg)](https://github.com/DashBrains/stoneforge/actions/workflows/ci.yml)

Stoneforge is a documentation-first design for a highly available, RocksDB-backed distributed key-value store. The target architecture uses ordered key ranges, an independent Raft group per range, gRPC for client and node communication, and automated placement, repair, and maintenance.

> [!IMPORTANT]
> Stoneforge is currently in the design and experimentation phase. The repository does **not** yet implement a distributed datastore.

## Current repository state

The current Kotlin/JVM executable is a local RocksDB `TransactionDB` throughput experiment. It writes random keys, compacts the database, and reads those keys back from a database under `data/`.

It does not currently provide:

- Raft consensus or replication;
- multiple nodes or automatic failover;
- sharding or range routing;
- gRPC services;
- the consistency and durability guarantees described in the design documents;
- production operations, security, backup, or upgrade tooling.

The architecture documents describe the intended system and must not be interpreted as implemented behavior.

## Target system

The first distributed milestone is intended to provide:

- namespaced byte keys and byte values;
- `Get`, `Put`, `Delete`, compare-and-set, and bounded range scans;
- lexicographically ordered, automatically split key ranges;
- one Raft consensus group per range;
- leader-only, quorum-committed writes;
- linearizable leader reads and explicitly requested stale follower reads;
- a replication-factor-three production default;
- RocksDB-backed durable state;
- automated, conservative replica repair and load placement;
- standalone-server and embeddable-library deployment models;
- versioned gRPC APIs for clients, nodes, and administration.

Cross-range transactions, MVCC, global snapshot scans, secondary indexes, range merging, watches/changefeeds, and multi-region consensus tuning are deferred until their protocols and guarantees are designed separately.

## Documentation

Start with the [documentation index](docs/README.md).

- [System overview](docs/architecture/00-system-overview.md)
- [Key model, consistency, and safety invariants](docs/architecture/01-key-model-and-consistency.md)
- [Architecture decisions](docs/adr/README.md)
- [Failure scenarios](docs/architecture/10-failure-scenarios.md)
- [Deployment models](docs/architecture/11-deployment-models.md)
- [Operations and SLOs](docs/architecture/12-operations-and-slo.md)
- [Technical references](docs/references.md)

Documentation uses these status terms:

- **Current** — directly supported by repository code.
- **Proposed** — intended design, not yet implemented or finalized.
- **Open** — an unresolved decision.
- **Deferred** — intentionally outside the initial scope.

## Local prototype warning

Running the current prototype creates or reuses a RocksDB database in `data/` relative to the process working directory. The database can grow substantially, and repeated runs are stateful unless that directory is removed deliberately. No benchmark result should be treated as representative of the future distributed system.

## Project principles

1. Safety is more important than availability when a quorum cannot be established.
2. Every acknowledged guarantee must have a precise durability and failure model.
3. Automated repair must be fenced, observable, rate-limited, and reversible where possible.
4. Stale metadata and retry uncertainty are normal protocol states, not exceptional edge cases.
5. The standalone server and embedded library must share one semantic core.
6. Design decisions that affect correctness, compatibility, or operations are recorded as ADRs.
