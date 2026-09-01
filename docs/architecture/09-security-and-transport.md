# Security and transport

> **Status: design target — not yet implemented.** The current prototype does not expose gRPC endpoints or mTLS configuration.

Standalone Stoneforge uses gRPC over HTTP/2 with TLS for client, peer-replication, and administration traffic. Plaintext listeners are not supported in a production profile. Listener classes may use separate ports and certificates, but every connection is mutually authenticated: the server validates the peer certificate and the client validates the server certificate chain and expected service identity.

## Identity and authorization

The proposed self-hosted bootstrap design uses an operator-generated (or operator-supplied) cluster CA, cluster ID, and one-time genesis token distributed out of band for first formation. Initial voters consume the matching genesis proof exactly once when they commit the initial metadata configuration. After formation, the metadata quorum issues, validates, consumes, revokes, and audits single-use enrollment tokens from its current linearizable state before a node becomes a learner; a token never changes a Raft quorum directly. Certificates chain to the cluster CA and encode a SPIFFE-like service identity or equivalent URI/SAN binding. This remains Proposed/not implemented under [ADR 0015](../adr/0015-bootstrap-discovery-and-authentication.md):

* node peer: `stoneforge://<cluster-id>/node/<node-id>`;
* client workload: `stoneforge://<cluster-id>/client/<principal>`;
* administrator: `stoneforge://<cluster-id>/admin/<principal>`.

The node ID in a peer certificate must match the ID registered in strongly consistent metadata. DNS names are routing hints, not authority. A node cannot join with a copied data directory and a new identity, nor with a valid certificate for a different cluster ID.

Authorization is least privilege and method-scoped. Client-facing policy is defined over stable logical resources: namespace and, where required, a key span or prefix within that namespace. The routed range enforces the policy, but a split, move, or new range ID does not require client reauthorization. Range IDs remain visible routing and fencing identifiers, not durable client authorization resources. Node-peer capability is different: peers may exchange replication and snapshot RPCs only for ranges to which strongly consistent metadata assigns them. Administrators manage membership, backups, and recovery.

The proposed authorization design uses metadata-versioned logical-resource policy bundles and short-lived cluster-CA issuer-signed credentials. A range policy-enforcement point validates the full namespace/action/key-or-span request before forwarding, proposal, or scan execution; policy evidence is quorum-confirmed, held only for a bounded local monotonic window, and fails closed on uncertainty. Retained mutation replay authenticates and canonicalizes the caller, checks its retained original binding, then applies current authorization **before** releasing any result. A denial returns `FORBIDDEN`, conceals whether a record exists, emits a redacted replay-denial audit event, and never becomes a new proposal. Peer assignment/lease authorization and separately scoped administration remain distinct. This is Proposed/not implemented under ADR 0008/0007; no exposed-server claim follows.

## Peer dispatch and fencing layers

Internal Raft delivery has three distinct validation layers:

1. **Transport admission** authenticates the peer and validates cluster ID, restore epoch, protocol compatibility, addressed node, and the existence of the addressed local range/replica or an explicit authorized bootstrap path. Permanent removal and tombstone fences are enforced here.
2. **Consensus adapter processing** receives an admitted opaque Raft payload and applies term, vote, log, and committed-configuration rules. A stale local directory generation or routing epoch is not, by itself, a blanket reason to discard traffic needed by a known assigned replica to catch up.
3. **Range and snapshot authorization** validates serving lifecycle, current assignment, snapshot identity/manifest, and operation lease before state-machine service or irreversible snapshot activation, learner promotion, or workflow finalization.

`descriptor_generation` and `routing_epoch` on ordinary internal envelopes are routing, diagnostic, and reconciliation inputs unless the Gate-A-selected Proposed transition protocol proves a particular rejection safe for its published phase and configuration identity. They are not substitutes for Raft's own term/log authority. Unknown replicas never receive blind adapter delivery; bootstrap and replacement require an authenticated, metadata-authorized path. ADR 0012 defines the selected phase-specific fencing direction, and [ADR 0015](../adr/0015-bootstrap-discovery-and-authentication.md) defines the selected bootstrap and unknown-replica admission direction; both remain release-blocking, unimplemented, and non-stable until Gate B.

## Transport rules

All RPCs have deadlines, request IDs, cluster ID, restore epoch, and protocol version. Sensitive responses and logs omit values, private keys, bearer material, and full certificate contents. Request IDs are safe to log and correlate across gRPC interceptors, consensus records, and node events.

gRPC retries are limited to calls declared idempotent. Writes use the durable session/sequence identity persisted by the range state machine; transport retry alone is insufficient, and uncertain retries must remain within the configured retained horizon under [ADR 0007](../adr/0007-idempotency-retention-and-garbage-collection.md). The multiplexed Raft `Exchange` path uses bounded envelopes and append batches, bounded global and per-range queues, fair scheduling, and a heartbeat/vote/control-message fast path or equivalent priority guarantee so one hot range cannot monopolize peer progress. [ADR 0016](../adr/0016-resource-limits-and-admission-contract.md) selects a committed versioned resource-limit profile and layered enforcement, but exact numerical limits and final admission/rejection wire semantics remain non-final; whether the implementation uses interleaving, a reserved control stream, or another measured scheduler also remains open. Snapshot bytes use the separate `TransferSnapshot` RPC rather than the ordered `Exchange` sequence, but still receive resumable checksummed chunks, authenticated operation leases, independent rate limits, and shared network/CPU/storage budgets.

Certificate rotation supports overlap: trust the old and new issuing material, issue new leaf certificates, verify peer connectivity, then remove old trust only after the overlap window. Revocation or an emergency trust cut requires fencing affected node identities in metadata and may reduce quorum; this is an operator event, not an automatic background action.

## Network exposure

A recommended standalone deployment places peer replication on a private network, exposes the client listener only to workload networks, and limits administration to a management network. Network segmentation complements rather than replaces mTLS. Metadata endpoints are bootstrap inputs, not authority: clients validate the configured cluster CA chain, expected cluster ID, and restore epoch on every connection and redirect, and fail closed on mismatch. The initial CA/endpoints are an operator-provisioned first-contact trust decision; ongoing node enrollment freshness comes from current quorum state, not a replayable static manifest. Restore-epoch validation alone cannot prove that a formerly valid authority artifact is current after an ordinary cluster change.

Local embedded mode uses in-process calls and inherits the host application's security boundary; it must not expose an unauthenticated loopback gRPC endpoint merely to reuse standalone code paths. An embedded distributed node uses the same authenticated peer transport, cluster identity checks, and authorization rules as a standalone node. The host may provide the listener/executor integration, but embedding does not weaken network security requirements.

## Security observability

Planned telemetry records TLS handshake failures by reason, CA/genesis/enrollment-token issuance, consumption and rejection events, directory-binding conflicts, CA rotation state, authorization and authorize-before-replay denials, policy-evidence expiry, unexpected cluster-ID assertions, replayed request IDs, protocol-version rejects, and snapshot integrity failures. Audit events for security-sensitive calls contain principal, method, target resource, request ID, policy revision where applicable, and outcome—not secrets, credentials, retained results, or data values.

Operational recovery procedures should preserve evidence and avoid copying raw credential files into tickets. See [Failure scenarios](10-failure-scenarios.md), [Bootstrap](../operations/bootstrap.md), and [Upgrade and rollback](../operations/upgrade-and-rollback.md).
