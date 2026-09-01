# ADR 0015 bootstrap-authority decision package

> **Disposition: Gate-A decision complete.** Owner and independent reviewer have signed off on the design in §8 below. It supplies planned verification, not implementation or passing evidence. It does not change [ADR 0015](../adr/0015-bootstrap-discovery-and-authentication.md): its **Status: Proposed** and **Release impact** remain authoritative until Gate B.

> **Revision note:** this package originally recommended a separate "Enterprise Bootstrap Authority" (EBA) — a standing, deployment-operated, threshold-signing service. The project owner correctly rejected that direction: Stoneforge is an open-source project intended for self-hosted operation, and requiring every operator to stand up a dedicated signing service before they can bootstrap a cluster is the wrong shape of dependency for that audience. Section 8 below replaces EBA with a design that needs no new service — it roots first-formation trust in operator-issued material (the same pattern etcd, Consul, CockroachDB, and Kubernetes all use) and roots ongoing enrollment freshness in the metadata Raft quorum Stoneforge already requires, rather than inventing a second consensus system just for bootstrap.

## 1. Decision identity

| Field | Value |
| --- | --- |
| Owning ADR | [ADR 0015 — Bootstrap discovery and authentication](../adr/0015-bootstrap-discovery-and-authentication.md) |
| Package | A1 — bootstrap authority |
| Package author | Documentation working draft |
| Accountable owner | **Project owner/maintainer.** For an open-source project of this size, the owner reasonably fills the decision-owner and required-approver roles directly rather than delegating to separate named enterprise functions. |
| Required approvers | Project owner/maintainer (security- and operations-relevant judgment applied directly, not split across separate named roles). |
| Independent Gate-A reviewer | This review chain (see [review 018](../reviews/018-independent-gate-a-review-and-chain-closure.md) and its follow-on) — did not author this package and is not the decision owner. |
| Date | 2026-08-31 (revised) |
| Current disposition | **Gate-A decision complete.** Recommend the operator-rooted, quorum-anchored design below. |
| Evidence state | All rows remain `planned` — Gate-A approval of a design is not Gate-B implementation evidence. |

A Gate-A design approval still leaves ADR 0015 **Proposed**. Only the Gate-B process in [review 015](../reviews/015-proposed-adr-acceptance-program.md) — real implementation plus passing required evidence — can authorize an ADR status change.

## 2. Blocked claim

The blocked claim is exactly ADR 0015's release impact: **exposed network clients and distributed node admission remain blocked**. No release may claim that an external client can authenticate the intended system range, that a new/replacement node can safely enroll, or that metadata-quorum recovery can establish a replacement authority, until Gate B.

## 3. Preserved current behavior

Until Gate B, the conservative behavior remains authoritative:

- Architecture 02's bootstrap address and redirect are inputs and hints, never authority; client discovery must not treat them as a production trust protocol.
- Architecture 09's mTLS identities, bootstrap manifest, rotation description, and peer admission layers are design targets, not implemented acceptance evidence.
- The bootstrap and metadata-quorum-recovery runbooks are explicitly unimplemented safety sketches; no CLI, manifest, automatic enrollment, TOFU fallback, or recovery promotion is authorized by this package.
- A missing, malformed, expired, superseded, or unverifiable bootstrap input fails closed. Private networking, DNS, file permissions, and a generally valid certificate do not substitute for authority validation.

## 4. Dependencies

| Dependency | Required relationship |
| --- | --- |
| ADR 0014 | Not consumed. The recommended protocol proves ongoing freshness from the metadata quorum's own linearizable committed state, not from timestamps, validity intervals, or a separate clock model. |
| Architecture 02 system range | The metadata quorum, once formed, becomes its own bootstrap authority for later enrollment; descriptors remain metadata/Raft authority as already described. |
| Architecture 09 transport | The selected protocol supplies pre-metadata (genesis) and ongoing (quorum-checked) authority for the mTLS and identity rules already described there; it does not weaken the three peer-dispatch layers. |
| Metadata membership / ADR 0012 | Node enrollment becomes an input to committed membership. A consumed join/enrollment token never changes a Raft quorum by itself and does not replace learner-plus-joint-consensus admission. |
| Recovery and backup | Recovery needs preserved cluster-CA/token issuance records, verified metadata backup evidence, and operator approval. It must retain the existing restore-epoch fence. |
| Compatibility plan | Bootstrap artifact schemas and CA/token rollout need additive/dual-read rollout and explicit floors. |

## 5. Non-negotiable constraints

Unchanged from the original package — the redesign must still preserve every ADR 0015 invariant:

1. An address or DNS name alone never establishes authority.
2. Routing metadata is trusted only after expected-cluster and bootstrap-authority validation.
3. A generally valid certificate alone cannot create or join a replica; first formation or metadata-authorized enrollment is required.
4. Node identity, durable directory, cluster ID, and restore epoch cannot be recombined into a second authoritative process.
5. Rotation has bounded overlap followed by committed cutover that makes stale/revoked authority unusable.
6. Disaster recovery uses preserved evidence and explicit operator authorization; it does not invent a new authority.
7. Production defaults fail closed; any reduced-verification exception is explicit, narrow, audited, and cannot weaken production mTLS or cluster validation.
8. Authority freshness/anti-replay is rooted in pre-metadata trust and does not depend only on restore epoch.

The design also preserves: cluster ID and restore epoch on every RPC; mTLS client/server identity validation; node-ID-to-certificate binding; assignment checks before peer service; range IDs as routing rather than bootstrap authority; and the existing prohibition on copying a local embedded directory into a distributed cluster.

## 6. Alternatives

| Alternative | Implementable form | Benefits | Rejected tradeoff / reason |
| --- | --- | --- | --- |
| A. Enterprise Bootstrap Authority (EBA) — originally recommended, now rejected as the required baseline | Separate, deployment-operated, threshold-signing pre-metadata authority service. | Strong freshness/recovery story with a dedicated authority. | Requires every operator to stand up and operate a second, highly-available signing service before running Stoneforge at all. Wrong fit for a self-hosted open-source project; the operational burden is disproportionate to the problem. Retained below only as an optional pluggable extension for operators who already run this kind of infrastructure and want it, never as the required path. |
| B. Deployment-pinned signed manifest only, re-presented on every bootstrap | Static signed manifest bundled with endpoint and trust data. | Simple, zero-service offline bootstrap. | A fresh/stateless caller can't distinguish a replayed formerly-valid manifest from current material after an ordinary membership/trust change — a signature alone is insufficient under ADR 0015 invariant 8. This is the gap the recommended design closes without adding a service (§8). |
| C. Enterprise workload identity (external IdP) | Trust an externally issued mTLS/JWT identity and discover metadata via DNS/service discovery. | Reuses identity infrastructure some operators already run. | Establishes who a peer is, not that its endpoint is current authority for this cluster; also assumes infrastructure most self-hosters don't have. Kept as an optional identity-source plug-in point, not the default. |
| D. TOFU / certificate pin on first contact | Remember first endpoint/certificate, detect later changes. | Lowest possible initial configuration burden. | Endpoint substitution at first contact succeeds; violates the explicit fail-closed and no-TOFU constraints. Rejected outright. |
| E. Timestamped manifest validity | Signed manifest with `not_before`/`not_after`. | Familiar certificate-like operation. | Requires unresolved cross-node clock/skew/delay assumptions (the exact thing ADR 0014 exists to avoid claiming lightly). Rejected. |
| **F. Recommended: operator-rooted first formation, quorum-anchored ongoing enrollment** | Operator generates a cluster CA and a one-time, single-use cluster join token via standard CLI tooling and distributes both out of band to the initial voters, exactly as etcd/Consul/CockroachDB/Kubernetes bootstrap; the metadata quorum, once formed, is a real Raft group and becomes its own authority for all later enrollment, checking join tokens against its own linearizable committed state rather than a re-presented static signature. | No new service to operate; reuses infrastructure (CA + Raft quorum) the system already needs; ongoing freshness comes from real consensus, which is a stronger and more honest freshness proof than a signed timestamp. | First-ever contact (before any quorum exists) is necessarily operator-bootstrapped, same limit every comparable system has — stated honestly rather than hidden behind a "solved" claim. |

## 7. Decision criteria

Unchanged from the original package: authority safety (no endpoint substitution, spoofed redirect, replayed material, copied directory, or generally-valid foreign certificate creates authority), freshness (a fresh caller rejects superseded material; an initialized caller never rolls back), availability, operational recoverability, compatibility, auditability, and measurable performance (enrollment latency, token issuance/consumption rate, join-request rejection reasons under the reference topology). Weighed additionally now: **operational burden on a self-hoster** — a design that requires standing infrastructure beyond what Stoneforge itself needs is a real cost, not a neutral implementation detail.

## 8. Selected direction

### Gate-A selected direction: operator-rooted genesis, quorum-anchored ongoing enrollment

No standing authority service. Trust is rooted in two things Stoneforge already needs or a self-hoster already has: an operator-controlled CA, and — once it exists — the metadata Raft quorum's own linearizable state.

#### First formation (one-time, operator-driven)

The operator runs standard tooling (e.g. `stoneforgectl cluster init`, in the shape of `cockroach cert`/`etcd`/`consul`'s bootstrap CLIs) to generate a **cluster CA** (or supply their own, if they already run one — pluggable, never mandatory), a **cluster ID**, and a single-use, high-entropy **genesis token**. The operator distributes the CA bundle and genesis token to the initial voter set out of band — scp, config management, a sealed secret, or simply typing it in, exactly how every comparable open-source system does first-node trust. No separate service is started for this step.

Each initial voter authenticates to its peers over mTLS chained to the cluster CA and presents proof of possession of the genesis token. The first node to observe a quorum-worth of matching genesis proofs proposes and commits the initial metadata configuration; the genesis token is consumed (durably invalidated in committed metadata) at that commit and can never authorize a second formation, even if captured afterward.

#### Ongoing enrollment (after first formation)

The metadata quorum is now a real, linearizable Raft group — and becomes its own bootstrap authority for everything after genesis, which is the key move that closes alternative B's gap without adding a service. An operator issues a **single-use enrollment token** for a specific join or replacement via an authenticated admin operation against the running quorum (`stoneforgectl node join-token create`), which commits the token's validity into metadata. A joining or replacement node authenticates via mTLS chained to the cluster CA and presents that token to an existing metadata leader; the leader validates it against **current committed metadata state**, not a re-checked signature. A consumed, expired, or explicitly revoked token is rejected because the quorum's own committed state says so — this is where freshness and anti-replay come from: the same consensus property (linearizability) the rest of the system already depends on, not a second signing infrastructure. The leader then records the token as consumed before creating a learner assignment; the token itself never promotes a learner or bypasses Raft's committed configuration.

#### Directory and copied-identity defense

Unchanged from the original design: a durable directory instance ID is generated on fresh initialization, sealed in the data directory, and bound to the node's public key in committed metadata. Startup rejects a mismatch, a duplicate active binding, or a data directory already bound to another node, cluster, or restore epoch.

#### Client bootstrap

A client is configured with the cluster CA bundle and the initial system-range endpoint list. It validates the server's certificate chain and cluster ID on every response — including every redirect — and never trusts an endpoint that doesn't chain to the configured CA under the expected cluster ID. As with any TLS-rooted system, a client's very first-ever connection has to trust its initial configuration somehow (this is the same limit every comparable system has, stated honestly rather than hidden); every connection after that revalidates CA chain, cluster ID, and restore epoch on every response, which is what the "fresh caller can reject superseded material" requirement actually needs going forward.

#### Rotation, compromise, and recovery

- **CA rotation** follows the overlap-then-cutover pattern already described in architecture 09: issue new leaf certificates trusted alongside the old CA, verify connectivity, then retire old trust after the overlap window. No new "authority generation" concept is needed beyond what certificate rotation already gives.
- **Compromise/revocation** uses the existing mechanism: fence the affected node identity in committed metadata (already described in architecture 09's "Revocation or an emergency trust cut requires fencing affected node identities in metadata"). An unconsumed but leaked enrollment token is revoked the same way — it's just another piece of committed metadata state.
- **Metadata-quorum disaster recovery** is unavoidably an operator-authorized action regardless of deployment scale, and stays exactly as demanding as the original design required: preserve evidence, generate a new restore epoch, rebuild from a verified backup, and — if trust material itself is suspect — re-issue a new cluster CA and genesis-equivalent token for the recovery set. The existing recovery runbook's isolation and old-identity fencing remain mandatory.
- **Reduced verification:** no production exception exists. A test-only local profile may use a generated test CA only when an explicit `non_production=true` artifact is present, network listeners are disabled or test-isolated, and an audit event records the exception — unchanged from the original design.

#### Optional pluggable extensions

Nothing above prevents an operator who already runs heavier infrastructure from layering it on: an external CA, an external identity provider for admin-token issuance, or (for an operator who genuinely wants it) a separate signing authority resembling alternative A. Those remain optional integration points, never the required baseline a self-hoster must stand up to run Stoneforge at all.

## 9. Contract effects

These are selected-direction implementation impacts. Review 020 applies the direction to ADR 0015 and indexes; the remaining listed sources are non-final follow-on work until implementation and Gate B.

| Surface | Future source impact |
| --- | --- |
| Architecture 02 | Replace the bootstrap-address sketch with cluster-CA/cluster-ID validation on every response including redirects, and explicit fail-closed path. |
| Architecture 09 | Specify cluster-CA distribution, genesis-token consumption, quorum-checked enrollment-token validation, node-directory binding, and audit metrics. Preserve mTLS and the three-layer peer dispatch. |
| `client-v1.proto` | Add only after Gate A a bootstrap discovery request/response carrying cluster ID/CA-chain proof metadata if needed; do not overload `RequestHeader`. |
| `admin-v1.proto` | Add guarded enrollment-token issuance/revocation and cluster-init/recovery-operation status; every method needs separate admin scope. |
| `internal-raft-v1.proto` | Preserve cluster/restore/node fields; add no bootstrap bypass to `Exchange`. The authenticated enrollment path stays separate from blind Raft delivery. |
| Durable state / snapshots | Version genesis-token consumption record, enrollment-token issuance/consumption/revocation records, directory instance ID, and cluster CA reference. Snapshots/metadata backup must preserve schema and checksum. |
| Error model | Define additive reasons only after Gate A, e.g. invalid/consumed/revoked enrollment token, CA-chain mismatch, cluster-ID mismatch; do not map authority failure to a redirect or generic retry without a safe path. |
| Compatibility | Token/record schemas use additive fields, explicit protocol floors, and retained recovery tooling for old formats. |
| Operations | Rewrite bootstrap, recovery, add/replace, and upgrade/rollback guidance with `cluster init`/`join-token create` CLI steps, evidence capture, and abort boundaries — no signer-quorum infrastructure to document. |
| Observability | Record genesis/enrollment token issuance and consumption, rejection reason, directory-binding conflicts, CA rotation state, and recovery-authorization events; never log secrets or full credentials. |

## 10. Invariant trace

| ADR 0015 item / invariant | Selected design section | Future authoritative source | Planned evidence ID |
| --- | --- | --- | --- |
| 1–2 trust anchor; validate bootstrap, redirects, descriptors, epoch | §8 client bootstrap | Architecture 02, 09; bootstrap API | BA-P0-01, 02, 03 |
| 3 node auth and identity bindings | §8 directory/copied-identity defense | Architecture 09; internal transport; bootstrap runbook | BA-P0-04, 05 |
| 4 first formation | §8 first formation | Bootstrap runbook; metadata lifecycle docs | BA-P0-06 |
| 5 ordinary/replacement/unknown replica | §8 ongoing enrollment | Architecture 03, 09; add/drain runbook | BA-P0-07 |
| 6 rotation | §8 rotation | Architecture 09; upgrade/rollback | BA-P0-08 |
| 7 compromise/revocation | §8 compromise | Architecture 09; recovery/add-drain operations | BA-P0-09 |
| 8 restore epochs | §8 recovery | Recovery runbook; admin/metadata schema | BA-P0-10 |
| 9 quorum disaster recovery | §8 recovery | Metadata-quorum recovery runbook | BA-P0-10 |
| 10 audit/expiry/compatibility | §9 | Architecture 09; compatibility plan | BA-P0-08, 11 |
| 11 fail closed / exception | §3, §8 reduced verification | Architecture 09; bootstrap runbook; error model | BA-P0-01, 11 |
| 12 freshness independent of restore | §8 ongoing enrollment | Architecture 02, 09; compatibility plan | BA-P0-03, 12 |
| Address is not authority; no unvalidated routing | §5, §8 | Architecture 02, 09 | BA-P0-01, 02 |
| No certificate-only join / no identity recombination | §5, §8 | Architecture 03, 09; storage/recovery | BA-P0-04, 05 |
| Bounded rotation / explicit recovery | §5, §8 | Operations bootstrap, recovery, upgrade | BA-P0-08, 10 |

## 11. P0 verification specification

All scenarios are **planned**. Each run retains source/build version, CA/token configuration, topology, seed, request and enrollment IDs, committed metadata records, audit log, packet/fault trace, node directories/checksums, and cleanup outcome. Pass threshold: 100 deterministic repetitions per supported topology plus a seeded fault campaign with no invariant failure; any failure stops the campaign and preserves artifacts.

| ID | Scenario and injection boundary | Oracle | Required topology/mode |
| --- | --- | --- | --- |
| BA-P0-01 | Substitute DNS/address, spoof redirect, wrong cluster ID/CA, and attempt TOFU/skipped chain validation before system-range lookup. | No descriptor or route is trusted; audit reason identifies validation failure; no fallback occurs. | 3 metadata voters, real mTLS; standalone and mixed embedded/standalone. |
| BA-P0-02 | Present a valid CA-chained certificate for the wrong cluster ID or wrong restore epoch; mutate endpoint/identity binding mid-session. | Caller rejects before routing; accepted connection matches cluster ID, CA chain, and restore epoch. | RF=3. |
| BA-P0-03 | Replay a consumed genesis token, a consumed enrollment token, and a revoked enrollment token, from both an initialized and a fresh caller. | Consumed/revoked tokens are rejected by current committed metadata state regardless of caller freshness; no replay succeeds. | 3-voter metadata quorum. |
| BA-P0-04 | Present a valid certificate for another cluster, a copied node key, or a copied data directory during join. | No learner/local replica is created; directory-instance and cluster bindings reject; audit is emitted. | Existing quorum, replacement host. |
| BA-P0-05 | Unknown-replica and replacement enrollment: kill leader between enrollment-token verification, token consumption, learner assignment, and joint/final config. | At most one token consumption and one learner identity; enrollment proof never changes quorum; restart reconciles safely. | RF=3, process kill/fault hooks. |
| BA-P0-06 | First formation with a duplicate genesis-token presentation, a wrong initial voter, and a partial initial-voter start. | One committed initial configuration or no authority; no second formation from a reused genesis token. | Clean isolated three-voter formation. |
| BA-P0-07 | Node replacement while old identity reconnects and while metadata is unavailable. | Old identity is fenced; replacement waits/fails closed; no simultaneous active binding. | RF=3, partition and reconnect. |
| BA-P0-08 | CA/leaf rotation: kill one metadata voter at each overlap/cutover step; attempt to use a certificate chained only to the retired CA after cutover. | Availability survives declared overlap quorum; post-cutover old-CA material is rejected. | 3 metadata voters. |
| BA-P0-09 | Revoke a compromised node identity and an unconsumed enrollment token; inject stale client bootstrap and peer traffic. | New bootstrap/enrollment fails for revoked authority; current assigned peers follow metadata fencing; auditable denial occurs. | RF=3 with mTLS. |
| BA-P0-10 | Lose metadata quorum; preserve/select competing backups; attempt recovery with missing operator approval, old node contact, and a valid recovery authorization. | Only one approved backup/new epoch forms; old nodes are fenced; writes stay disabled until reconciliation. | Isolated recovery topology. |
| BA-P0-11 | Attempt test-only reduced-verification artifact on production listener/cluster ID, and permitted isolated test profile. | Production rejects; permitted profile is explicit, network-isolated, and audited. | Standalone plus local test profile. |
| BA-P0-12 | Mixed-version/schema upgrade and rollback before/after protocol floor; malformed/truncated token or manifest. | Compatible nodes use common schema; unsafe old caller fails clearly; parser fails closed without unbounded allocation. | N/N+1, standalone and embedded distributed. |

## 12. Implementation plan

1. Implement `stoneforgectl cluster init` (CA + cluster ID + genesis token generation) and `stoneforgectl node join-token create` (authenticated admin operation against a running quorum).
2. Implement genesis-token consumption at initial-configuration commit and enrollment-token issuance/consumption/revocation as ordinary committed metadata records.
3. Implement client-side cluster-ID/CA-chain validation on every response, including redirects.
4. Implement the directory-instance binding and copied-identity defense (carried over unchanged from the original design).
5. Implement CA rotation using the existing overlap/cutover pattern from architecture 09; implement revocation via existing metadata fencing.
6. Implement metadata-quorum recovery's CA/token re-issuance path for the case where trust material itself is suspect.
7. Update the future authoritative sources listed in §9 and implement BA-P0-01 through BA-P0-12.
8. Run Gate B: retain all artifacts, commission an independent evidence assessment, and only then request explicit approval to change ADR 0015 status/release block.

## 13. Evidence ledger

| Evidence ID | State | Artifact location | Environment / execution date | Result | Owner | Reviewer |
| --- | --- | --- | --- | --- | --- | --- |
| BA-P0-01 through BA-P0-12 | `planned` | To be assigned under retained CI evidence store | Not executed | No result; not Gate-B evidence | Project owner | Independent Gate-B evidence assessor (may be an external reviewer, or the owner using a documented independent process) |

Gate-B aggregation rule: ADR 0015 is ineligible until every required P0 row is `passing`, or an independent reviewer approves a documented `not-applicable` rationale; any `planned`, `implemented`, or `quarantined` row keeps the ADR Proposed.

## 14. Disposition

**Gate-A decision complete.** The recommended direction is operator-rooted genesis (CA plus one-time join token, distributed out of band, no new service) with ongoing enrollment freshness anchored in the metadata quorum's own committed state. This design change was made specifically to fit Stoneforge's nature as a self-hosted open-source project rather than an enterprise product. It does not supply passing evidence and does not alter ADR 0015's **Proposed** status or release block — only Gate B (implementation plus passing required evidence) can do that.
