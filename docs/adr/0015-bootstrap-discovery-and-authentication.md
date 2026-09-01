# ADR 0015: Bootstrap discovery and authentication

- **Status:** Proposed
- **Date:** 2026-08-31
- **Release impact:** Exposed network clients and distributed node admission remain blocked until a bootstrap trust, discovery, enrollment, and recovery mechanism is accepted and verified.

## Context

A client begins with bootstrap addresses for the system range, and a new or replacement node must establish cluster membership before ordinary range-assignment checks can authorize it. A reachable endpoint, DNS name, redirect, or valid certificate chain alone does not prove that the peer represents the intended Stoneforge cluster or its current metadata authority. Without a complete initial-trust protocol, an endpoint substitution or stale recovery configuration can redirect clients or admit nodes under the wrong authority.

The design requires cluster identity, restore-epoch fencing, mutual authentication, and metadata-authorized peer capability. Gate A selects operator-rooted genesis and quorum-anchored ongoing enrollment for the first trustworthy cluster view, trust rotation, and metadata-quorum-loss recovery; implementation and verification remain pending.

## Gate-A selected protocol requirements

The selected Proposed protocol defines:

1. the trust anchor and integrity protection for initial system-range endpoints and cluster identity;
2. how clients validate bootstrap responses, redirects, descriptor authority, and restore epoch before trusting routing metadata;
3. mutual node authentication and binding among certificate/service identity, cluster ID, durable node ID, and metadata membership;
4. first-cluster formation and initial metadata-voter enrollment without circularly trusting uncommitted metadata;
5. ordinary node addition, replacement, and unknown-replica bootstrap authorization;
6. endpoint, trust-anchor, issuing-CA, and leaf-certificate rotation with safe overlap and rollback;
7. compromise response, revocation, removed-node fencing, and prevention of copied-identity or copied-data-directory admission;
8. integration with restore epochs so every pre-restore process and stale bootstrap artifact fails closed;
9. metadata-quorum disaster recovery, including which preserved evidence can re-establish authority and which operator approvals are required;
10. audit, observability, expiry, and compatibility behavior for every trust transition;
11. fail-closed client and node behavior when bootstrap trust is absent or misconfigured, including whether any reduced-verification exception exists and how it is made explicit, scoped, and auditable; and
12. freshness and anti-replay for bootstrap authority artifacts independently of restore epochs, including which pre-metadata trust state can reject a formerly valid but superseded artifact after ordinary membership, endpoint, or trust changes. If the selected mechanism uses timestamps or validity intervals rather than monotonic version/generation evidence, it must define clock-skew, delay, and conservative uncertainty assumptions with the same rigor required for time-based freshness by [ADR 0014](0014-bounded-staleness-time-model.md).

**Gate-A selected direction:** use operator-rooted genesis and quorum-anchored ongoing enrollment, with no standing bootstrap-authority service. An operator generates or supplies a cluster CA, cluster ID, and one-time genesis token, distributing the CA material and token out of band to initial voters. Matching genesis proof permits one committed initial metadata configuration, which consumes the token. Thereafter the metadata quorum's linearizable committed state issues, consumes, and revokes single-use enrollment tokens; mTLS binds node identity and cluster/restore epoch, and token consumption never bypasses learner/joint-consensus membership. Clients validate the configured CA chain, expected cluster ID, and restore epoch on every response and redirect. Rotation uses overlap/cutover, and recovery uses preserved evidence and explicit operator approval. Artifact schemas and verification remain planned; this selection does not change the Proposed status or release impact.

## Required invariants

- Possession of an address or DNS name never establishes cluster authority by itself.
- A client does not trust routing metadata until it has authenticated the expected cluster and validated the bootstrap authority under the Gate-A-selected Proposed protocol.
- A node cannot join or create a local replica merely because it presents a generally valid certificate; metadata-authorized enrollment or an explicit first-formation proof is required.
- A node identity, durable directory, cluster ID, and restore epoch cannot be recombined to create a second authoritative process.
- Rotation preserves a bounded overlap in which valid members remain available while stale or revoked authority becomes unusable after the committed cutover.
- Disaster recovery requires explicit preserved evidence and operator authorization; it never silently invents a new metadata authority.
- Production bootstrap clients and enrollment components fail closed rather than silently enabling trust on first use, skipping certificate-chain or expected-identity validation, or accepting an endpoint without the Gate-A-selected Proposed authority binding. Any reduced-verification exception is explicit, narrowly scoped, auditable, and cannot weaken production mTLS or cluster-authority validation.
- Bootstrap authority artifacts have freshness and anti-replay protection rooted in trust available before metadata is accepted. Restore-epoch fencing remains mandatory but is not the sole defense against replay of a formerly valid artifact after a non-restore transition.

## Required verification

P0 tests must cover endpoint substitution, topology-spoofing redirects, wrong-cluster and wrong-restore-epoch bootstrap, first formation, duplicate identity, copied data directories, node replacement, unknown-replica bootstrap, certificate and trust-anchor rotation, partial rotation, revocation, stale bootstrap artifacts after restore, metadata-quorum recovery, and mixed standalone/embedded distributed enrollment. They must also attempt silent trust-on-first-use fallback, skipped chain/identity validation, and unbound endpoint acceptance; verify explicit audit evidence for any permitted non-production exception; and replay a formerly valid bootstrap artifact after ordinary node replacement, membership/endpoint change, and trust rotation without relying on a restore-epoch change.

## Consequences while proposed

- The selected operator-CA/token and metadata-quorum protocol is Proposed and unimplemented; superseded signed-manifest sketches are not the selected security mechanism.
- Private networking and file permissions may reduce exposure but do not satisfy the trust protocol.
- Exposed network clients and distributed node admission remain blocked until a concrete mechanism satisfying these invariants is accepted and verified; accepting this requirements record alone is not sufficient.
