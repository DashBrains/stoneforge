# ADR 0001: Module and deployment boundaries

- **Status:** Accepted
- **Date:** 2026-08-29

## Context

Stoneforge is a distributed, range-partitioned key-value store. Its public API, replica-to-replica coordination, persistence, and operator controls have different callers, trust levels, failure modes, and compatibility requirements. Letting those concerns leak through one process-wide service makes range movement, testing, and operational hardening difficult.

The project requirement commits the external API to gRPC. It does not yet commit a process topology, an authentication system, a container model, or a particular internal RPC transport.

## Direction

Organize the server around these logical modules:

1. **Client API** — validates gRPC requests, applies authentication and admission policy, resolves a key to a range, and maps domain errors to the public contract.
2. **Range router / descriptor cache** — owns descriptor lookup, staleness handling, and retry hints. It does not own user data.
3. **Range replica** — owns a single range's replicated state machine, Raft lifecycle, read-consistency policy, and split state transitions. Range merging is a deferred future extension.
4. **Consensus adapter** — isolates the selected Raft library from range state-machine code and exposes durable-log, message, tick, and membership primitives.
5. **Storage engine** — provides RocksDB-backed atomic writes, snapshots, and local metadata namespaces; it has no network-facing API.
6. **Internal transport** — carries authenticated replica traffic and snapshots. Its wire contract is distinct from the public client API.
7. **Administration plane** — provides privileged cluster, node, range, and maintenance operations through a separate gRPC service.

A production node may initially host the client API, administration plane, router, internal transport, and many range replicas in one executable. These are module boundaries, not a premature microservice mandate. Range replicas are independently schedulable and movable units, but are not separate OS processes by default.

The same engine is packaged as a standalone node or embedded library. Embedded local mode may run without networking and explicitly has no quorum availability; embedded distributed-node mode joins a cluster through the same authenticated peer protocol and preserves all consensus semantics. Packaging adapters own lifecycle and resource integration but cannot bypass routing, consensus, or storage invariants. See [deployment models](../architecture/11-deployment-models.md).

Public and administration APIs use versioned gRPC protobuf contracts under `stoneforge.*.v1`. Internal RPC messages use a separately versioned protobuf contract and are never treated as a supported client surface.

## Consequences

- Business operations flow from client API to routing to the addressed range replica; the storage engine is reached only through replica/consensus code.
- A transport or Raft-library change is localized behind adapters instead of changing client handlers.
- Privileged administrative methods can have distinct authentication, audit, and rate-limit policies.
- Co-located deployment keeps the initial operational footprint small while preserving future process separation.

## Resolved directions

- gRPC is the public client and administration RPC protocol.
- Standalone and embedded packaging share one semantic engine; embedded mode may host either a local engine or a full distributed node.
- Ranges are the unit that owns replicated user data and consensus state.
- Storage is local to a node; it is not exposed as a remote database API.

## Open implementation choices

- Exact executable packaging and whether control-plane functions later become separate services.
- Authentication, authorization, TLS, and certificate-rotation mechanisms.
- Internal transport implementation and connection multiplexing model.
- Admission-control limits, scheduling model, and observability framework.
