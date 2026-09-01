# ADR 0008: Authorization resource boundaries

- **Status:** Proposed
- **Date:** 2026-08-29
- **Release impact:** Public API stabilization and exposed-server production claims remain blocked until authorization enforcement and propagation are accepted and tested.

## Context

Stoneforge namespaces are stable logical keyspaces. Ranges are movable routing and fencing units whose identifiers, bounds, and replica sets change through split and placement workflows. Client protocols expose range metadata for routing, but tying durable client grants to range IDs would make authorization change whenever internal sharding changes.

Peer traffic has a different trust boundary. A node must prove that strongly consistent metadata assigns it to the addressed range before it may exchange Raft or snapshot traffic.

## Gate-A selected direction

Separate client policy from peer capability:

- client-facing authorization is expressed over a principal, action, namespace, and optionally a key span or prefix within that namespace;
- the routed range enforces the policy for the requested keys, but split, move, or range-ID replacement does not require client reauthorization;
- range IDs remain client-visible routing/fencing identifiers, not stable authorization resources;
- node-peer replication and snapshot capability is range-assignment based and fenced by cluster identity, restore epoch, node identity, current assignment, and the relevant operation lease where applicable; and
- administrator authority is method- and resource-scoped separately from client and peer permissions.

**Gate-A selected direction:** use metadata-versioned policy bundles and a range policy-enforcement point. A workload authenticates with mTLS and presents a compact signed identity credential from a **cluster-trusted issuer**: normally an operator-controlled cluster CA/issuer, with an explicitly trusted external issuer permitted as an integration; neither a project-operated issuer nor an enterprise identity provider is required. Credentials establish canonical identity, not stale authorization grants. The PEP uses quorum-confirmed current-policy-revision evidence with a proposed five-second local monotonic expiry and fails closed when it cannot refresh that evidence. It authorizes the complete logical namespace/span/action before proposal, keeps peer assignment capability and separately scoped admin authority distinct, and authorizes the current canonical principal before disclosing any retained idempotency result. A denial conceals retained-result existence and never reproposes the mutation. Policy grammar, final credential/wire shape, numerical propagation bound, and all verification remain planned/non-final; this selection does not change the Proposed status or release impact.

## Required invariants

- A range split or replica move cannot expand or reduce a client's logical namespace/span authorization merely because routing identities changed.
- Every operation authorizes the complete key or span; range-local batching and scans cannot use routing boundaries to bypass policy boundaries.
- A valid client principal is rejected outside its authorized namespace/action/span.
- A peer not currently assigned to a range cannot replicate, vote, or install/serve a snapshot for it, even if it has a certificate valid elsewhere in the cluster.
- Revocation and policy-version changes fail closed within a documented propagation contract.
- Audit records identify principal, action, stable logical resource, routed range, policy decision/version, request ID, and outcome without recording values or secrets.
- The selected authorize-before-release rule is deterministic and auditable: a retained result is disclosed only to the currently authorized same canonical principal, and denial neither creates a new mutation effect nor reveals record existence.

## Required verification

P0 security tests must cover authorization across range split and movement, span endpoints and empty keys, batch and scan boundary checks, stale policy caches, revocation, wrong-cluster and wrong-range peer traffic, snapshot transfer from an unassigned node, and mixed standalone/embedded distributed deployments. Revocation tests must include retrying an already committed mutation with the same idempotency identity and verify the deterministic replay-or-denial policy selected jointly with ADR 0007.

## Consequences while proposed

- Architecture documents state the approved logical distinction between namespace/span client policy and range-assignment peer capability.
- The selected authorization mechanism remains Proposed and non-final; policy grammar and final wire representation remain subject to Gate-B implementation and verification.
- Public API stabilization and exposed-server production claims remain blocked. Accepting this requirements scope alone does not lift the block; a concrete enforcement and propagation mechanism satisfying it must be accepted and verified.
