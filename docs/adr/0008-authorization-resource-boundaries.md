# ADR 0008: Authorization resource boundaries

- **Status:** Proposed
- **Date:** 2026-08-29

## Context

Stoneforge namespaces are stable logical keyspaces. Ranges are movable routing and fencing units whose identifiers, bounds, and replica sets change through split and placement workflows. Client protocols expose range metadata for routing, but tying durable client grants to range IDs would make authorization change whenever internal sharding changes.

Peer traffic has a different trust boundary. A node must prove that strongly consistent metadata assigns it to the addressed range before it may exchange Raft or snapshot traffic.

## Proposed direction

Separate client policy from peer capability:

- client-facing authorization is expressed over a principal, action, namespace, and optionally a key span or prefix within that namespace;
- the routed range enforces the policy for the requested keys, but split, move, or range-ID replacement does not require client reauthorization;
- range IDs remain client-visible routing/fencing identifiers, not stable authorization resources;
- node-peer replication and snapshot capability is range-assignment based and fenced by cluster identity, restore epoch, node identity, current assignment, and the relevant operation lease where applicable; and
- administrator authority is method- and resource-scoped separately from client and peer permissions.

This record does not yet select policy syntax, credential claims, token format, policy-distribution mechanism, cache invalidation, key-span encoding, external identity integration, or the exact public API fields. Those details require review before the ADR can be accepted or an externally consumable API can be frozen.

## Required invariants

- A range split or replica move cannot expand or reduce a client's logical namespace/span authorization merely because routing identities changed.
- Every operation authorizes the complete key or span; range-local batching and scans cannot use routing boundaries to bypass policy boundaries.
- A valid client principal is rejected outside its authorized namespace/action/span.
- A peer not currently assigned to a range cannot replicate, vote, or install/serve a snapshot for it, even if it has a certificate valid elsewhere in the cluster.
- Revocation and policy-version changes fail closed within a documented propagation contract.
- Audit records identify principal, action, stable logical resource, routed range, policy decision/version, request ID, and outcome without recording values or secrets.

## Required verification

P0 security tests must cover authorization across range split and movement, span endpoints and empty keys, batch and scan boundary checks, stale policy caches, revocation, wrong-cluster and wrong-range peer traffic, snapshot transfer from an unassigned node, and mixed standalone/embedded distributed deployments.

## Consequences while proposed

- Architecture documents state the approved logical distinction between namespace/span client policy and range-assignment peer capability.
- The precise authorization contract and wire representation remain open.
- Public API stabilization and exposed-server production claims remain blocked until the enforcement and propagation model is accepted and tested.
