# Control plane and metadata range

> **Status: design target — not yet implemented.** The current repository contains a local RocksDB workload only; it does not yet provide a Stoneforge cluster, a metadata service, or the APIs described here.

Stoneforge separates a small, strongly consistent **metadata range**—the system range defined in [Routing and control plane](02-routing-and-control-plane.md)—from the replicated user-data ranges it governs. The control plane is the authority for cluster membership, node identities, range descriptors, replica assignments, placement constraints, operation leases, and restore epochs. It is deliberately small: user keys and values never live in metadata.

## Metadata range

The metadata/system range is a fixed, replicated keyspace with an odd voting replica count (three by default, five only when a failure-domain analysis justifies it). It uses a leader-based consensus log. A metadata write is committed only after a quorum of voters, including the leader's durable copy, acknowledges the same log position. Reads that affect routing, membership, fencing, or recovery are leader reads or quorum-confirmed linearizable reads; followers may serve only explicitly stale observability reads.

The initial implementation target is one metadata range per cluster. Splitting metadata into multiple ranges is deferred because it would introduce cross-range atomicity and recovery complexity. Metadata storage is local durable storage beneath the consensus log, with checksum verification and snapshotting.

### Records and invariants

| Record | Purpose | Required invariant |
| --- | --- | --- |
| `cluster/config` | immutable cluster ID, protocol floor, restore epoch | Created once; changing it requires a new epoch. |
| `nodes/<node-id>` | endpoint, certificate identity, liveness, labels, state | A node ID is never silently reused for a different disk identity. |
| `ranges/<range-id>` | key bounds, generation, replicas, leader hint | Live data keyspace has non-overlapping, gap-free descriptors. |
| `operations/<id>` | repair, move, drain, restore workflow state | A resource has at most one active conflicting operation lease. |
| `backups/<id>` | sealed-cut manifest digest, source epoch, coordinator lease/fencing token, per-range seals/pins, retention state | A backup is usable only if its closed manifest and referenced objects validate; only one backup cut/seal/upload workflow is active. |

A descriptor change carries a monotonically increasing generation. A routing-relevant descriptor transaction atomically allocates one globally monotonic routing epoch, binds it to every descriptor in that change set, and advances the persistent counter within the same metadata commit; its identity includes `restoreEpoch`, and it never wraps. Clients and data nodes reject a stale generation, return the current descriptor when safe, and never infer ownership from a cached endpoint alone. A durable reconfiguration intent is reconciled to the range's committed `ConfigJoint`/`ConfigFinal` fact, not used to change quorum. Learner, joint, and final phases publish explicit non-serving/serving roles and exact `raft_configuration_id` values.

## Five independent state axes

Stoneforge models five different entities with qualified state fields. They are related by controller invariants but are not aliases and must not be collapsed into one generic lifecycle enum.

| Axis | Entity and authority | Transition owner | Key distinction |
| --- | --- | --- | --- |
| `node_state` | A node identity; [Topology and placement](08-topology-and-placement.md) | Metadata administration and drain/maintenance workflows | Describes placement eligibility and node lifecycle, not the health of every hosted replica. |
| `replica_membership_state` | One replica's consensus membership; [Raft replication and membership](03-raft-replication-and-membership.md) | The range Raft group through learner and joint-consensus entries | `Learner`, `Voter`, and `Removed` are consensus facts. `Leader` is an elected role layered on voter membership, not another configuration class. |
| `replica_health_state` | One replica's serving/maintenance condition; [Replication and repair](07-replication-and-repair.md) | Replica observations plus the repair controller | `Healthy`, `Degraded`, `CatchingUp`, `Draining`, `Failed`, and `Tombstoned` do not rewrite the committed voter set. |
| `range_lifecycle_state` | One logical range; [Range lifecycle and splits](04-range-lifecycle-and-splits.md) | Replicated range entries plus atomic directory publication | `SERVING`, split preparation/fence, retirement, and tombstone describe key ownership, not replica health. |
| `operation_state` | One durable control-plane workflow; [administrative API](../api/admin-v1.proto) | Metadata transaction and lease-fenced worker | `PENDING`, `RUNNING`, `PAUSED`, `NEEDS_OPERATOR`, `COMPLETE`, `FAILED`, and `CANCELLED` describe workflow progress, not resource state. |

Controllers may derive actions from combinations, but each authoritative field changes only through its own protocol. Expected combinations include an `Active` node hosting a `Failed` replica, a `Draining` node still hosting current voters while evacuation progresses, and a `SPLIT_FENCED` range whose replicas remain healthy voters. High-risk combinations must fail closed: a `Removed` or `Tombstoned` replica must not serve, a completed removal operation must not substitute for final committed Raft configuration, and a terminal operation record is not by itself proof that the affected node, replica, or range reached a desired state. Recovery and reconciliation compare all five axes and resume or escalate a durable operation rather than guessing from shared words such as `Draining` or `Tombstoned`.

## Decision path

1. A client is configured out of band with the operator's cluster CA, cluster ID, and initial system-range endpoints, validates mTLS/CA chain and expected cluster ID, and validates those bindings on every redirect.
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

The planned administrative API is gRPC and is reachable only with administrator authorization. The exhaustive RPC method list and message shapes are owned by the non-final [administrative proto](../api/admin-v1.proto); examples include inspection, range splitting, replica changes, drains, backup, and restore. Mutating calls require a request ID, an expected cluster ID and restore epoch, and a caller-visible operation ID. The service records the request ID durably so a timeout can be retried without duplicating a membership action.

Commands and API names in this document are **not yet implemented**. Operators should use only release-provided tooling once it exists; direct modification of metadata files is unsupported.

## Observability

No numerical availability, latency, clock, or recovery objective is asserted before reproducible performance and fault evidence exists. The proposed production profile requires verified three-zone placement; that is a safety constraint, not an SLO.

Every metadata mutation emits an audit event with principal, request ID, operation ID, before/after descriptor generation, routing/restore epoch, and result. Metrics include quorum health, leader changes, commit latency, reconfiguration intent phase and reconciliation conflict, epoch allocation and remaining space, stale descriptor rejects, operation lease expiry, backup seal/pin state, and manifest-verification failures. Alerts distinguish loss of quorum from degraded single-voter conditions according to an operator-selected policy, without publishing numerical SLOs.

See [Replication and repair](07-replication-and-repair.md), [Topology and placement](08-topology-and-placement.md), and the [metadata quorum recovery runbook](../operations/recover-metadata-quorum.md).
