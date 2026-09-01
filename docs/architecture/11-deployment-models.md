# Deployment models and engine boundaries

> **Status: proposed design — not yet implemented.** Packaging must not create divergent data semantics.

Stoneforge has one semantic core with three deployment profiles. The core owns range routing, Raft groups, deterministic state-machine application, RocksDB lifecycle, snapshots, and maintenance workflows. Adapters own how the core is configured, started, networked, observed, and stopped.

## Profiles

| Profile | Intended use | Networking | Availability model |
| --- | --- | --- | --- |
| Local embedded | Development, tests, local durable application state | In-process API; no listener required | One process and storage device; no quorum fault tolerance |
| Embedded distributed node | An application hosts a full Stoneforge node | Authenticated gRPC peer/client transport supplied or enabled by the host | Same quorum model as standalone, subject to real failure-domain independence |
| Standalone node | Dedicated cluster daemon/service | Stoneforge-owned client, peer, and admin listeners | Same quorum model as embedded distributed nodes |

The embedded API may also expose an in-process client connected to the hosted node. It must not bypass routing, Raft, authorization, admission control, or state-machine validation for distributed operations.

## Shared engine contract

All profiles use the same definitions of:

- byte-key ordering and range ownership;
- write acknowledgement and read consistency;
- idempotency and retry outcomes;
- Raft command encoding and state-machine application;
- RocksDB format, snapshot format, and recovery checks;
- error taxonomy and protocol feature gates.

A standalone server is therefore an adapter around the engine, not a second implementation. A behavior that cannot be exercised through the shared engine is a design smell and requires an ADR.

## Lifecycle ownership

An embedded host must explicitly supply or accept ownership of:

- stable node and cluster identity;
- an exclusive data directory and filesystem lock;
- executors or thread budgets for Raft ticks, apply, snapshots, compaction coordination, and RPC;
- network listeners for a distributed node;
- credentials and certificate rotation callbacks;
- metrics, logs, tracing, and fatal-error reporting;
- graceful shutdown deadlines.

Opening the same data directory from two engine instances is rejected. `close()` stops admission, drains accepted work to the documented boundary, stops Raft/network activity, closes RocksDB, and reports whether shutdown completed cleanly. It does not invent a cluster-wide durability guarantee for requests that never committed.

## Resource isolation

The embedded host and Stoneforge compete for CPU, memory, file descriptors, disk bandwidth, and scheduler time. The embedded API must support explicit budgets and reject configurations that omit mandatory safety reserves. Host thread starvation or a blocked callback must be visible as degraded health rather than silently causing election storms.

Standalone defaults may own dedicated executors and listeners. Embedded defaults should avoid global executors, shutdown hooks, process exits, mutable system properties, or hidden port binding.

## Failure-domain accounting

Placement uses physical/process failure domains rather than API packaging:

- replicas in the same process fail together;
- replicas on the same host share host, kernel, power, and usually disk failure;
- containers on one host are not independent host failure domains;
- shared storage can correlate otherwise separate nodes.

The sole proposed production profile is RF=3 data voters and RF=3 metadata voters, each with one voter in each of three verified zones and no shared storage for metadata bootstrap. Labels or storage independence that are missing, duplicate, stale, dishonest, or unverifiable fail closed. A cluster must report topology violations and `UnsafeTopology`, and must not call rack-, host-, single-/two-domain, or three co-located embedded replicas a production-safe placement; those profiles remain development/test only pending a separately evidenced decision.

## Migration between profiles

Changing a distributed node between embedded and standalone packaging is allowed only when identity, data directory, binary/storage compatibility, and network ownership are preserved. It is a controlled stop-and-restart, not a replica clone.

Moving data from a local embedded store into a distributed cluster uses a versioned export/import or backup/restore workflow. Copying the local RocksDB directory into a cluster node is unsupported because it lacks cluster identity, range membership, and consensus history.

## Compatibility boundary

The public gRPC API is the cross-process compatibility surface. The embedded API may offer language-native convenience types, but each operation maps to the same domain command and result. The exact language and binary compatibility policy remain open until the implementation language and module layout are selected; see [ADR 0001](../adr/0001-module-and-deployment-boundaries.md).
