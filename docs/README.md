# Stoneforge documentation

This directory is the design authority for Stoneforge. It defines the intended semantics, component boundaries, safety invariants, operational expectations, and staged implementation scope for a highly available RocksDB-backed multi-Raft key-value store.

Nothing described here is implemented unless it is explicitly marked **Current** and can be traced to repository code.

## Status vocabulary

| Status | Meaning |
| --- | --- |
| **Current** | Backed by code in this repository. |
| **Proposed** | Intended direction, subject to validation and ADR evolution. |
| **Open** | A decision is unresolved and must not be treated as a contract. |
| **Deferred** | Intentionally excluded from the initial distributed release. |

This documentation status describes design and implementation maturity. An ADR's separate [decision status](adr/README.md#adr-decision-status) records whether a particular direction is proposed or accepted.

## Recommended reading order

### Product and architecture

1. [System overview](architecture/00-system-overview.md)
2. [Key model and consistency](architecture/01-key-model-and-consistency.md)
3. [Routing and control plane](architecture/02-routing-and-control-plane.md)
4. [Raft replication and membership](architecture/03-raft-replication-and-membership.md)
5. [Range lifecycle and splits](architecture/04-range-lifecycle-and-splits.md)
6. [Storage and recovery](architecture/05-storage-and-recovery.md)
7. [Control plane](architecture/06-control-plane.md)
8. [Replication and repair](architecture/07-replication-and-repair.md)
9. [Topology and placement](architecture/08-topology-and-placement.md)
10. [Security and transport](architecture/09-security-and-transport.md)
11. [Failure scenarios](architecture/10-failure-scenarios.md)
12. [Deployment models](architecture/11-deployment-models.md)
13. [Operations and SLOs](architecture/12-operations-and-slo.md)

### Decisions and protocols

- [Architecture Decision Record index](adr/README.md)
- [Proposed ADR acceptance program](reviews/015-proposed-adr-acceptance-program.md) — decision lifecycle and Gate-B evidence path for ADRs 0007–0016
- [Gate-A application assessment](reviews/020-assessment-of-review-019-and-gate-a-application.md) — records application of completed Gate-A selections across ADRs and authoritative design sources
- [ADR decision-package portfolio](decisions/README.md) — Gate-A-complete selected directions; implementation evidence remains planned
- [Implementation tasks](tasks/README.md) — every ADR's remaining work split into modular, single-commit, independently audited tasks; completing an ADR's task list is the precondition for requesting its Gate-B evidence assessment
- [Technology evaluations](evaluations/README.md) — source-backed Kotlin/JVM, Go, Rust, Raft, RocksDB, and gRPC research with a scoped first-POC selection
- [POC stack recommendation](evaluations/poc-stack-recommendation.md) — selects Kotlin/JVM + Apache Ratis as the first disposable path, chosen for fit with the required narrow-adapter boundary, and ranks the alternatives
- [Implementation-language comparison](evaluations/implementation-language-comparison.md) — Kotlin/JVM-first POC ranking that preserves the current JVM-compatible ADR boundary and leaves production language selection open
- [ADR 0003 Raft-library evaluation](evaluations/0003-raft-library-evaluation.md) — Apache Ratis-first JVM spike order, SOFAJRaft as a close second, adapter gates, and planned conformance experiments; no production library/version approved
- [RocksDB and Raft persistence integration](evaluations/rocksdb-and-raft-persistence-integration.md) — binding and storage-interface research; no physical Raft-log layout selected
- [Client gRPC design](api/client-v1.proto)
- [Internal Raft transport design](api/internal-raft-v1.proto)
- [Administrative gRPC design](api/admin-v1.proto)
- [Canonical error model](api/error-model.md)
- [Security and transport](architecture/09-security-and-transport.md)

The `.proto` files are concrete, non-final design artifacts. They are not connected to the build and do not represent a stable or implemented API.

### Operations

- [Cluster bootstrap](operations/bootstrap.md)
- [Add and drain a node](operations/add-and-drain-node.md)
- [Recover a failed replica](operations/recover-failed-replica.md)
- [Recover metadata quorum](operations/recover-metadata-quorum.md)
- [Backup and restore](operations/backup-and-restore.md)
- [Upgrade and rollback](operations/upgrade-and-rollback.md)

### Verification strategy

- [Correctness matrix](testing/correctness-matrix.md)
- [Fault-injection plan](testing/fault-injection-plan.md)
- [Compatibility plan](testing/compatibility-plan.md)
- [Performance methodology](testing/performance-methodology.md)

### Sources

- [Technical references and attribution policy](references.md)

## Initial v1 design boundary

The initial distributed release is designed around:

- byte-oriented namespaced keys and values;
- ordered half-open key ranges `[start_key, end_key)`;
- one Raft group per range;
- a replicated metadata authority;
- replication factor three as the normal production policy;
- leader-only writes acknowledged after quorum commit and local durable apply;
- linearizable leader reads by default;
- opt-in stale follower reads with applied-position metadata;
- atomic mutations and batches only when all affected keys belong to one range;
- automatic size-based range splitting;
- learner-based replica replacement and joint-consensus membership changes;
- standalone and embedded packaging over a shared engine.

Distributed mutation implementation and production-readiness claims are blocked until the proposed [idempotency retention and garbage-collection ADR](adr/0007-idempotency-retention-and-garbage-collection.md) has an accepted and verified bounded, crash-safe mechanism. Public API stabilization and exposed-server production claims are separately blocked until the [authorization resource-boundary ADR](adr/0008-authorization-resource-boundaries.md) has an accepted and verified enforcement and propagation model. Exposed network clients and distributed node admission also require an accepted and verified [bootstrap discovery and authentication protocol](adr/0015-bootstrap-discovery-and-authentication.md). Distributed writes and stable client/internal size contracts require an accepted and verified [resource-limits and admission contract](adr/0016-resource-limits-and-admission-contract.md). The selected Gate-A directions for all remaining Proposed ADRs are recorded in their ADR bodies and decision packages and are applied across the authoritative architecture, API, operations, error, compatibility, and verification sources; [review 020](reviews/020-assessment-of-review-019-and-gate-a-application.md) assesses that full source application. The [ADR acceptance program](reviews/015-proposed-adr-acceptance-program.md) defines the required Gate-B evidence and acceptance gates. Neither Gate-A completion nor this documentation application lifts a blocker.

The following are deferred: cross-range transactions, global serializable snapshots, MVCC history, secondary indexes, range merging, changefeeds, and specialized multi-region replication.

## Documentation ownership rules

A future change that modifies externally visible semantics, on-disk compatibility, consensus behavior, range ownership, failure handling, or operational procedures must update the corresponding design document. A change to an accepted architectural decision must add a superseding ADR rather than silently rewriting history.

Each concept has one authoritative home:

| Concept | Authority |
| --- | --- |
| System boundaries and terminology | [System overview](architecture/00-system-overview.md) |
| Client-visible guarantees | [Key model and consistency](architecture/01-key-model-and-consistency.md) |
| Range ownership and routing | [Routing and control plane](architecture/02-routing-and-control-plane.md) |
| Consensus and reconfiguration | [Raft replication and membership](architecture/03-raft-replication-and-membership.md) |
| Range lifecycle and splitting | [Range lifecycle and splits](architecture/04-range-lifecycle-and-splits.md) |
| Local persistence and crash recovery | [Storage and recovery](architecture/05-storage-and-recovery.md) |
| Metadata authority and durable workflows | [Control plane](architecture/06-control-plane.md) |
| Replica repair | [Replication and repair](architecture/07-replication-and-repair.md) |
| Topology and placement | [Topology and placement](architecture/08-topology-and-placement.md) |
| Security and transport | [Security and transport](architecture/09-security-and-transport.md) |
| Failure responses and safety boundaries | [Failure scenarios](architecture/10-failure-scenarios.md) |
| Deployment packaging and lifecycle | [Deployment models](architecture/11-deployment-models.md) |
| Health, automation, and readiness | [Operations and SLOs](architecture/12-operations-and-slo.md) |
| Incident procedures | [Operations documents](operations/) |
| Durable design rationale | [ADRs](adr/README.md) |

Summaries in other files should link back to the authority instead of redefining the contract.
