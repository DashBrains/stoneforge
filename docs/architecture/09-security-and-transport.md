# Security and transport

> **Status: design target — not yet implemented.** The current prototype does not expose gRPC endpoints or mTLS configuration.

Standalone Stoneforge uses gRPC over HTTP/2 with TLS for client, peer-replication, and administration traffic. Plaintext listeners are not supported in a production profile. Listener classes may use separate ports and certificates, but every connection is mutually authenticated: the server validates the peer certificate and the client validates the server certificate chain and expected service identity.

## Identity and authorization

A cluster has a private certificate authority or an explicitly configured enterprise trust chain. Certificates encode a SPIFFE-like service identity or equivalent URI/SAN binding:

* node peer: `stoneforge://<cluster-id>/node/<node-id>`;
* client workload: `stoneforge://<cluster-id>/client/<principal>`;
* administrator: `stoneforge://<cluster-id>/admin/<principal>`.

The node ID in a peer certificate must match the ID registered in strongly consistent metadata. DNS names are routing hints, not authority. A node cannot join with a copied data directory and a new identity, nor with a valid certificate for a different cluster ID.

Authorization is least privilege and method-scoped. Client-facing policy is defined over stable logical resources: namespace and, where required, a key span or prefix within that namespace. The routed range enforces the policy, but a split, move, or new range ID does not require client reauthorization. Range IDs remain visible routing and fencing identifiers, not durable client authorization resources. Node-peer capability is different: peers may exchange replication and snapshot RPCs only for ranges to which strongly consistent metadata assigns them. Administrators manage membership, backups, and recovery.

The policy syntax, credential claims, token minting, and external identity integration remain **open decisions** for a dedicated authorization ADR and are not yet implemented. Until they are resolved, documentation must not imply that file access controls alone protect an exposed server.

## Transport rules

All RPCs have deadlines, request IDs, cluster ID, restore epoch, and protocol version. Sensitive responses and logs omit values, private keys, bearer material, and full certificate contents. Request IDs are safe to log and correlate across gRPC interceptors, consensus records, and node events.

gRPC retries are limited to calls declared idempotent. Writes use an application idempotency key persisted by the range state machine; transport retry alone is insufficient, and uncertain retries must remain within the retained horizon being decided in [ADR 0007](../adr/0007-idempotency-retention-and-garbage-collection.md). Replication streams use flow control and bounded message sizes. Snapshot transfer uses resumable, checksummed chunks and an authenticated operation lease; it is rate-limited independently from foreground client traffic.

Certificate rotation supports overlap: trust the old and new issuing material, issue new leaf certificates, verify peer connectivity, then remove old trust only after the overlap window. Revocation or an emergency trust cut requires fencing affected node identities in metadata and may reduce quorum; this is an operator event, not an automatic background action.

## Network exposure

A recommended standalone deployment places peer replication on a private network, exposes the client listener only to workload networks, and limits administration to a management network. Network segmentation complements rather than replaces mTLS. Metadata endpoints are bootstrap inputs and should be integrity-protected through deployment configuration; clients validate the cluster ID after connecting.

Local embedded mode uses in-process calls and inherits the host application's security boundary; it must not expose an unauthenticated loopback gRPC endpoint merely to reuse standalone code paths. An embedded distributed node uses the same authenticated peer transport, cluster identity checks, and authorization rules as a standalone node. The host may provide the listener/executor integration, but embedding does not weaken network security requirements.

## Security observability

Planned telemetry records TLS handshake failures by reason, authorization denials, certificate expiry horizon, unexpected cluster-ID assertions, replayed request IDs, protocol-version rejects, and snapshot integrity failures. Audit events for security-sensitive calls contain principal, method, target resource, request ID, and outcome—not secrets or data values.

Operational recovery procedures should preserve evidence and avoid copying raw credential files into tickets. See [Failure scenarios](10-failure-scenarios.md), [Bootstrap](../operations/bootstrap.md), and [Upgrade and rollback](../operations/upgrade-and-rollback.md).
