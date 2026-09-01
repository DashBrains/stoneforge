# Bootstrap a Stoneforge cluster

> **Status: runbook design — not yet implemented.** The commands, manifests, gRPC services, and health checks below are proposed interfaces. Do not attempt them against the current repository.

This procedure creates a new networked cluster whose initial voters may run as standalone processes, embedded distributed nodes, or a reviewed mixture. Local embedded mode is a separate single-node profile and cannot be promoted by copying its data directory into a quorum cluster.

## Preconditions

* A reviewed topology has at least three metadata-voter hosts in distinct zones or equivalent failure domains.
* Each host has independent durable storage, operational clock monitoring, sufficient repair reserve, and a stable node address.
* A cluster ID has been generated once and recorded in protected deployment configuration.
* An operator-controlled cluster CA, or an explicitly configured external CA integration, can issue distinct node and administrator mTLS certificates.
* Firewall policy permits peer gRPC only among nodes, client gRPC from workloads, and administration gRPC from the management network.
* The operator has a tested backup-object location, even though a new cluster has no data to protect yet.

Do not place all voters on one host, one shared volume, or one failure domain. A three-node configuration tolerates one failed voter, not two.

## Proposed bootstrap sequence

1. Allocate a persistent data directory for each intended node. Record the storage device identity; do not clone preinitialized directories.
2. Using proposed `cluster init`-shaped tooling, generate (or supply) the operator-controlled cluster CA, cluster ID, and one-time high-entropy genesis token. Distribute the CA bundle and token out of band only to the initial voters. Issue distinct peer and administrator certificates bound to the cluster ID. This is a Gate-A design sketch, not an implemented CLI or trust protocol: no DNS/address, redirect, generally valid certificate, static manifest, or TOFU fallback establishes authority.
3. Start each node with an `--initial-cluster`-shaped configuration only for first formation. Each initial voter presents mTLS identity chained to the cluster CA and proof of the matching genesis token. The node creates a durable directory-instance identity and refuses startup when it conflicts with its certificate, node binding, cluster, restore epoch, or existing directory.
4. Wait for the metadata group to elect one leader and commit the initial configuration. The proposed design consumes the genesis token in that same committed metadata transition, so it cannot form a second authority. Confirm that all intended voters report the same cluster ID, restore epoch, member list, and committed index.
5. Register topology labels and storage capacity. Verify that every metadata voter is in a distinct zone and that no node reports an expiring certificate, clock warning, or disk-reserve violation.
6. Create initial data ranges and replicas through the administrative gRPC API. Confirm each range is `Healthy`, has its expected RF, and has no outstanding learner, repair, or topology-violation condition.
7. Install monitoring and alerts before admitting workload traffic: metadata quorum, certificate expiry, under-replication, disk reserve, backup-manifest validation, and repair guardrail pauses.
8. Capture a baseline metadata backup and record its manifest digest, even if no user ranges exist. This validates access and recovery configuration.

Future tooling may resemble `stoneforgectl cluster init`; its syntax is **not yet implemented**. It would create CA/cluster-ID/genesis-token material without logging token or key material. Every mutating request should carry a durable operation identity, return an operation ID, and be safe to re-query after a timeout.

## Validation checklist

| Check | Expected result |
| --- | --- |
| mTLS peer connection | All members authenticate with the configured cluster ID and node identity. |
| Metadata quorum | One leader, three voters, and committed membership on all voters. |
| Failure domains | One metadata voter per required zone; violations block production readiness. |
| Routing | A client lookup returns a descriptor generation and routes a test request to its leader. |
| Data durability | A test write is acknowledged only after quorum and remains readable after one follower restart. |
| Observability | Dashboards/alerts receive node, range, consensus, and audit events. |
| Backup | Manifest is immutable, checksummed, and independently readable. |

## Embedded profiles

### Local embedded bootstrap

Local embedded mode is configured within the application and creates one exclusively locked local data directory. It has no bootstrap manifest, membership API, mTLS peer traffic, or availability quorum. It is suitable for development and explicitly accepted single-host deployments only. Export or take a supported backup before moving local data into a distributed cluster; never attach its live directory to a networked node.

### Embedded distributed-node enrollment

An embedded distributed node follows the same Gate-A-selected Proposed ADR-0015 bootstrap trust protocol, stable node identity, mTLS enrollment, topology labeling, storage validation, and protocol-version checks as a standalone node. The host application additionally declares ownership of listeners, credentials, executors, resource budgets, health callbacks, and shutdown sequencing. Mixed standalone/embedded clusters are supported only when every voter occupies a valid independent failure domain. Packaging cannot be used to bypass placement rules or peer authentication.

## Abort and cleanup

Before any data ranges are admitted, an unsuccessful first bootstrap can be abandoned by stopping all nodes and deleting only the newly created, verified-empty cluster directories and bootstrap credentials. Once metadata or user data has been committed, treat the cluster as recoverable state: preserve disks, manifests, and audit logs, and use the recovery process rather than re-running bootstrap. See [metadata quorum recovery](recover-metadata-quorum.md) and [Security and transport](../architecture/09-security-and-transport.md).
