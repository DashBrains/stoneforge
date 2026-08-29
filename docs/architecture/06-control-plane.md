# Control plane and metadata range

> **Status: design target — not yet implemented.** The current repository contains a local RocksDB workload only; it does not yet provide a Stoneforge cluster, a metadata service, or the APIs described here.

Stoneforge separates a small, strongly consistent **metadata range**—the system range defined in [Routing and control plane](02-routing-and-control-plane.md)—from the replicated user-data ranges it governs. The control plane is the authority for cluster membership, node identities, range descriptors, replica assignments, placement constraints, operation leases, and restore epochs. It is deliberately small: user keys and values never live in metadata.

## Metadata range

The metadata/system range is a fixed, replicated keyspace with an odd voting replica count (three by default, five only when a failure-domain analysis justifies it). It uses a leader-based consensus log. A metadata write is committed only after the leader and a quorum of voters durably acknowledge the same log position. Reads that affect routing, membership, fencing, or recovery are leader reads or quorum-confirmed linearizable reads; followers may serve only explicitly stale observability reads.

The initial implementation target is one metadata range per cluster. Splitting metadata into multiple ranges is deferred because it would introduce cross-range atomicity and recovery complexity. Metadata storage is local durable storage beneath the consensus log, with checksum verification and snapshotting.

### Records and invariants

| Record | Purpose | Required invariant |
| --- | --- | --- |
| `cluster/config` | immutable cluster ID, protocol floor, restore epoch | Created once; changing it requires a new epoch. |
| `nodes/<node-id>` | endpoint, certificate identity, liveness, labels, state | A node ID is never silently reused for a different disk identity. |
| `ranges/<range-id>` | key bounds, generation, replicas, leader hint | Live data keyspace has non-overlapping, gap-free descriptors. |
| `operations/<id>` | repair, move, drain, restore workflow state | A resource has at most one active conflicting operation lease. |
| `backups/<id>` | manifest digest, source epoch, retention state | A backup is usable only if its manifest and referenced objects validate. |

A descriptor change carries a monotonically increasing generation. Clients and data nodes reject a request carrying a stale generation, return the current descriptor when safe, and never infer ownership from a cached endpoint alone. Membership changes and range configuration changes are serialized through metadata transactions.

## Decision path

1. A client obtains a signed bootstrap endpoint and establishes mTLS.
2. It issues `LookupRange(key)` to the metadata leader or a cached metadata follower capable of forwarding it.
3. The metadata service returns a descriptor, replica set, generation, and bounded cache TTL.
4. The client sends the data request to the range leader, including the descriptor generation and an idempotency token for writes.
5. A generation mismatch or `NotLeader` response causes a metadata refresh; it is not retried blindly against an old replica set.

The metadata leader is a coordinator, not an unbounded job runner. Long tasks are represented as durable operation records and executed by nodes with fenced leases. A worker must renew its lease through a committed metadata update before continuing; failure to renew stops it at a safe checkpoint.

## Consistency boundaries

* Metadata mutations are linearizable and durably committed before they are announced to clients or acted on by data replicas.
* A range configuration transition uses joint consensus: add/catch up a learner, enter a joint old-and-new configuration, then finalize the new voter set. Removing a voter before a replacement is caught up is forbidden.
* Data placement is not considered complete merely because metadata says so. The operation record remains `CatchingUp` until the target confirms the required log or snapshot position; only then may metadata finalize the membership change.
* A restore increments `restoreEpoch`. All data and metadata messages include the epoch, so pre-disaster processes cannot rejoin or write into the restored cluster.

## Embedded and standalone deployments

The same engine supports three explicit profiles:

- **local embedded:** an application process hosts a single-node engine with no metadata quorum, automatic failover, or distributed durability guarantee;
- **embedded distributed node:** the host process owns the lifecycle of a full networked Stoneforge node that joins a standalone cluster and participates in metadata and data Raft groups; and
- **standalone node:** a dedicated Stoneforge process owns networking, storage, maintenance workers, and process lifecycle.

Quorum guarantees depend on independent failure domains, not packaging. Multiple embedded replicas in one host process or on one machine are correlated and do not count as independent production fault tolerance. Three metadata voters across independent failure domains are the minimum supported production topology for either networked packaging. Local embedded data can be migrated through a documented export/import or backup/restore workflow; it is not silently promoted into a distributed cluster.

## Control-plane API surface

The planned administrative API is gRPC and is reachable only with administrator authorization. It exposes `GetCluster`, `ListNodes`, `ListRanges`, `GetOperation`, `BeginDrain`, `CancelOperation` (when still safe), `CreateBackup`, and `BeginRestore`. Mutating calls require a request ID, an expected cluster ID and restore epoch, and a caller-visible operation ID. The service records the request ID durably so a timeout can be retried without duplicating a membership action.

Commands and API names in this document are **not yet implemented**. Operators should use only release-provided tooling once it exists; direct modification of metadata files is unsupported.

## Observability and SLO assumptions

The design assumes a control-plane availability objective of 99.95% per calendar month for a three-voter metadata range, excluding planned maintenance and failures that remove quorum. It assumes voters are placed in distinct zones or equivalent fault domains, durable writes normally complete within 50 ms, and clock skew stays below 250 ms. These are deployment assumptions, not guarantees by the current prototype.

Every metadata mutation emits an audit event with principal, request ID, operation ID, before/after descriptor generation, and result. Metrics include quorum health, leader changes, commit latency, pending configuration changes, stale descriptor rejects, operation lease expiry, and backup-manifest verification failures. Alerts distinguish loss of quorum (page immediately) from a single unavailable voter (urgent but non-paging if quorum remains).

See [Replication and repair](07-replication-and-repair.md), [Topology and placement](08-topology-and-placement.md), and the [metadata quorum recovery runbook](../operations/recover-metadata-quorum.md).
