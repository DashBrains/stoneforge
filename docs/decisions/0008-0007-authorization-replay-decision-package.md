# ADRs 0008/0007 authorization-and-replay decision package

> **Disposition: Gate-A decision complete.** This package selects a proposed authorization/replay direction, approved by the project owner and independently reviewed. All verification is planned. It does not change [ADR 0008](../adr/0008-authorization-resource-boundaries.md) or [ADR 0007](../adr/0007-idempotency-retention-and-garbage-collection.md): both retain **Status: Proposed** and their existing **Release impact** blocks until Gate B.

## 1. Decision identity

| Field | Value |
| --- | --- |
| Owning ADRs | ADR 0008, plus ADR 0007 only for its required authorization/revocation interaction |
| Package | A2 — authorization/replay |
| Accountable owners | Project owner/maintainer, applying security and API-contract judgment directly rather than through separate named enterprise roles |
| Required approvers | Project owner/maintainer |
| Independent Gate-A reviewer | This review chain (see [review 018](../reviews/018-independent-gate-a-review-and-chain-closure.md) and its follow-on) — did not author this package and is not the decision owner |
| Date | 2026-08-31 (revised) |
| Current disposition | **Gate-A decision complete; recommend metadata-versioned policy with short-lived signed credentials and authorize-before-replay.** |
| Evidence state | All evidence is `planned`. |

This package intentionally does not select ADR 0007's identity format, retained horizon, post-expiry outcome, watermark/GC, pressure, snapshot, split, or durable-format mechanism. Those remain A3 decisions. It does select the shared rule required by ADR 0007 item 10 and invariant 8.

## 2. Blocked claim

The blocked claims remain exact:

- ADR 0008: **public API stabilization and exposed-server production claims remain blocked** until authorization enforcement and propagation are accepted and tested.
- ADR 0007: **distributed mutation implementation and production-readiness claims remain blocked** until the complete idempotency protocol is selected and evidenced; this package cannot clear that broader block.

No API may represent its non-final fields as stable authorization semantics, and no server may claim a supported replay-after-revocation behavior before Gate B.

## 3. Preserved current behavior

Until Gate B, the authoritative behavior is the existing Proposed design:

- Client authority is logically namespace/action/span based; ranges are routing/fencing units, not durable authorization resources.
- Peer traffic remains separately constrained by cluster ID, restore epoch, node identity, current assignment, and operation lease where relevant; it is not authorized by client policy.
- Architecture 09's mTLS identity examples and policy language are design targets. The prototype has no exposed gRPC/mTLS/authz implementation.
- The API error reasons `UNAUTHORIZED` and `FORBIDDEN` remain non-final design intent; a timeout remains indeterminate and retry uses the same idempotency key within the eventually selected horizon.
- The Gate-A-selected replay rule is authorize-before-retained-result release. It remains Proposed and must not be treated as released behavior before Gate B.

## 4. Dependencies

| Dependency | Relationship |
| --- | --- |
| ADR 0015 | Bootstrap authority must authenticate expected cluster/service/node identities before credential issuer and policy authority are meaningful to exposed endpoints. |
| ADR 0007 A3 | This package supplies its principal/authorization interaction only. A3 must bind selected idempotency identity/fingerprint/result records to the fields below and preserve the selected rule through GC, snapshot, recovery, and split handoff. |
| ADR 0016 | Request/token/policy sizes, cache queues, audit buffering, and retained-proof capacity classification consume ADR 0016's selected profile and eventually require Gate-B-accepted numerical limits; this package does not redefine them. |
| Architecture 01/02/04 | Complete range-local batch/span enforcement and split/move routing are prerequisites for proving logical-resource authorization survives topology changes. |
| Architecture 09/03 | mTLS peer identity and assignment/lease checks remain independent of client policy; metadata cannot replace committed Raft configuration. |
| Compatibility plan | Token claims, policy records, audit schema, durable replay binding, and protocol floors need versioned rollout and downgrade rules. |

## 5. Non-negotiable constraints

The selected design must meet all ADR 0008 invariants and the coupled ADR 0007 invariant:

1. Split/move/range-ID replacement never changes a client's namespace/span authorization.
2. Each operation validates its complete key/span; batching and scans cannot bypass boundaries.
3. Valid principals are denied outside authorized namespace/action/span.
4. Unassigned peers cannot replicate, vote, or serve/install snapshots for a range despite a certificate valid elsewhere.
5. Revocation and policy-version changes fail closed within a documented propagation contract.
6. Audit records include principal, action, logical resource, routed range, policy decision/version, request ID, and outcome, without values or secrets.
7. A replay after permission/principal-state change follows one deterministic, auditable rule; it never creates a new effect or bypasses current authorization.
8. ADR 0007 retained replay is same-identity/same-fingerprint only; conflicts are rejected, and pressure/expiry never silently submit an uncertain retry as new.

## 6. Alternatives

| Alternative | Implementable form | Benefits | Rejected tradeoff / reason |
| --- | --- | --- | --- |
| **A. Recommended: metadata-versioned policy and signed credentials, authorize-before-replay** | Short-lived, issuer-signed workload credential; strongly consistent policy revision/bundle; range policy-enforcement point; bounded cache; current authorization before retained-result lookup. | Separates identity from policy, retains logical resource semantics, bounds revocation, and prevents a revoked caller from learning/replaying a prior result. | Requires policy distribution/health and makes revocation visible as a replay denial rather than a result. |
| B. Authorize only original mutation; always replay retained result | Bind result to original principal and return it even if now revoked. | Maximizes retry completion. | A revoked subject can learn a result after losing permission; current authorization is bypassed at the response boundary. |
| C. Treat retry as a new authorized mutation after revocation | Re-check current policy and re-propose if allowed. | Simple handler path. | Can produce a second effect; directly violates idempotency/replay safety. |
| D. Range-ID ACLs | Grants name range IDs/current replicas. | Local lookup is simple. | Split/move changes client rights, violating logical-resource invariance. |
| E. Stateless signed JWT with no online policy/revocation check until expiry | Token includes all grants and short expiry. | Low policy-plane load. | Cannot provide a reliable bounded revocation contract shorter than token lifetime, and policy changes are difficult to audit per request. |
| F. Central synchronous authorization call for every operation | Every range asks an external PDP. | Immediate centralized decisions. | Adds a hard availability/latency dependency on every data operation and risks policy-plane overload; does not by itself solve durable replay binding. |

## 7. Decision criteria

- **Safety and confidentiality:** no range transition expands grants; denied retries reveal neither stored result nor whether it exists.
- **Revocation:** a documented bound exists from committed policy change to enforcement; cache uncertainty fails closed rather than serving beyond the bound.
- **Determinism:** the state machine can record/replay the same request fingerprint/result without re-executing it, while the request boundary applies current authorization deterministically.
- **Availability:** temporary policy-plane unavailability has explicit `RETRY_LATER`/fail-closed behavior and does not produce a new mutation.
- **Operability:** owners can inspect policy revision convergence, token key rotation, denial/replay audit events, and assignment denials without collecting data values.
- **Compatibility:** claims/records are additive, issuer/key rotation overlaps safely, mixed-version floor prevents unrecognized durable bindings, and downgrade does not reinterpret old authorization records.
- **Performance:** measure decision latency, policy convergence, cache hit/miss, revocation tail, audit cost, and span/batch evaluation cost under RF=3 and mixed packaging.

## 8. Selected direction

### Gate-A selected direction: versioned policy bundles with current authorization before retained-result release

Select a **metadata-versioned authorization policy** backed by a **cluster-trusted issuer**. The normal self-hosted form is an operator-controlled cluster CA/issuer; an explicitly trusted external issuer is a permitted integration. Neither a project-operated issuer nor an enterprise identity provider is required. A workload first authenticates through mTLS to an identity that contains canonical `issuer`, `subject`, `cluster_id`, credential key ID, and credential epoch. It presents a compact issuer-signed access credential with those claims plus audience, nonce/token ID, and expiry for transport/session management. Credentials convey identity, not an unbounded stale copy of authorization grants.

A strongly consistent metadata policy record assigns each canonical subject (or reviewed group) actions over a namespace plus a half-open key span or explicit prefix encoding. Each policy update commits a monotonic `policy_revision`; the policy bundle has a digest and issuer/key set. Each range runs a policy-enforcement point (PEP) that evaluates the entire request before forwarding/proposal/scan execution:

- point operations require the requested action and the complete `(namespace, key)` grant;
- batch requires every operation/key and does not partially authorize or partially propose;
- scan requires the whole requested span be contained by one grant; a range boundary, empty key, unbounded end, or prefix encoding is evaluated with the canonical unsigned-byte rules;
- admin calls use separately enumerated method/resource scopes; and
- peer `Exchange`/snapshot authorization stays on the existing authenticated assignment/lease path, never client policy.

Policy bundles are pushed from the metadata authority and fetched on miss. A PEP may use a bundle only while it holds authenticated **current-revision evidence** from a metadata-quorum read confirming that bundle revision was current when the evidence was received. The PEP records receipt on its local monotonic clock and expires the evidence after the proposed **5-second** window; a newer observed revision invalidates older entries immediately. Because any commit after the confirming read occurs within the already-running local window, this bounds successful use of a superseded policy without comparing clocks across nodes. If the PEP cannot refresh current-revision evidence within the window, it fails closed: non-mutating calls return the selected unavailable/retry path and mutations are not proposed. The five-second value is a candidate Gate-A bound awaiting measurement and review, not existing behavior. Emergency revocation publishes a higher revision and triggers immediate push; cache uncertainty still fails closed.

### Joint ADR 0007 replay rule

At original successful apply, the eventual ADR 0007 retained record must bind: canonical original subject/issuer, credential-independent principal identity, namespace, requested action, canonical key/span scope, request fingerprint, idempotency identity, original policy revision, deterministic result digest/representation, and committed/applied index. It must not store credentials, raw values, or secret claims.

On retry with the same idempotency identity:

1. authenticate the caller and canonicalize subject/issuer;
2. validate request fingerprint and logical resource/action against the retained record where present;
3. perform **current** PEP authorization against the current policy revision for that same subject and full resource; and
4. only if both original-identity binding and current authorization pass, return the retained deterministic result without proposing/applying a mutation.

If current authorization is denied or the canonical subject/issuer differs, return `FORBIDDEN`, **conceal whether a retained result exists**, and write an audit event `replay_denied_after_authorization_change` containing principal hashes/IDs permitted by audit policy, resource identity, idempotency-record digest, current/recorded policy revisions, request ID, range, and outcome—but no value/result. A privileged, separately authorized incident-audit query may correlate the record without causing replay or disclosing it to the requester. If the record is absent because A3's selected retention protocol says proof expired, A3's explicit post-expiry outcome applies; this package does not choose it. Under no denial path is the request proposed anew.

Key/issuer rotation preserves canonical issuer/subject across credential replacement. A credential key change alone does not prevent replay; principal disablement, subject change, or authorization removal does.

## 9. Contract effects

These are selected-direction implementation impacts. Review 020 applies the direction to the owning ADRs and indexes; the remaining listed sources are intentionally non-final follow-on work until implementation and Gate B.

| Surface | Future source impact |
| --- | --- |
| Architecture 01 | Define canonical authorization evaluation for point/batch/scan and state the authorize-before-replay boundary; retain A3 ownership of horizon/expiry. |
| Architecture 02/04 | State that routing metadata cannot alter logical grants; specify authorization evaluation across split/move and child inherited retained records. |
| Architecture 09 | Replace open policy mechanism with issuer claims, policy revision/bundle verification, quorum-confirmed current-revision evidence and local expiry, separate admin scopes, audit schema, and preserved peer assignment checks. |
| `client-v1.proto` | Potentially add credential presentation/interceptor contract and response policy-revision metadata; do not add range-ID grants. Ensure no idempotency result field leaks on denial. |
| `admin-v1.proto` | Add policy administration, policy-revision observation, issuer/key rotation, and privileged audit-correlation methods only with separate scopes and operation IDs. |
| `internal-raft-v1.proto` | Keep peer headers/assignment fencing; do not carry client grants. Add only versioned policy-distribution/control messages if metadata push is not a separate service. |
| Durable state / snapshots / split | A3 must version and transfer the retained record's canonical principal/action/resource/policy-revision binding exactly once to the owning child; snapshots/recovery preserve it. |
| Error model | Define denial/credential/policy-unavailable behavior and whether a distinct additive reason is needed. `FORBIDDEN` on replay denial must not disclose record existence; unavailable policy proof must not become new mutation admission. |
| Compatibility | Dual-read claim/policy/record schemas; use common policy-record floor before writing non-readable binding fields; test issuer rotation, rollback, restore, and N/N+1. |
| Operations / observability | Add policy rollout/revocation controls, cache-convergence alert, issuer-key rotation, audit retention/redaction, policy revision lag, and a break-glass incident-audit approval procedure. |

## 10. Invariant trace

| Owning item / invariant | Selected design section | Future authoritative source | Planned evidence ID |
| --- | --- | --- | --- |
| ADR 0008 client policy namespace/span; routed enforcement | §8 policy model/PEP | Architecture 01, 09; client API | AR-P0-01, 02 |
| ADR 0008 range IDs not resources / split-move stability | §8 PEP + §9 | Architecture 02, 04, 09 | AR-P0-02 |
| ADR 0008 peer capability/assignment | §8 peer separation | Architecture 03, 09; internal Raft API | AR-P0-03 |
| ADR 0008 admin scopes | §8/§9 | Architecture 09; admin API | AR-P0-04 |
| ADR 0008 policy syntax/claims/distribution/revocation open item | §8 selected credentials, bundle/revision, quorum-confirmed current-revision evidence, 5-second local window | Architecture 09; compatibility/operations | AR-P0-05, 06 |
| ADR 0008 audit invariant | §8 replay rule; §9 | Architecture 09; operations | AR-P0-07 |
| ADR 0008 replay-after-revocation invariant | §8 joint replay rule | ADR 0007 future A3, error model, client API | AR-P0-08, 09 |
| ADR 0007 item 10 authorization change | §8 joint replay rule | ADR 0007, architecture 01/09 | AR-P0-08, 09 |
| ADR 0007 retained replay/fingerprint/conflict/expiry invariants | §5, §8 boundaries | ADR 0007 A3; error model | AR-P0-09, 10 |
| ADR 0007 split ownership / snapshot and recovery interaction | §9 durable/split effects | Architecture 04/05; fault plan | AR-P0-11 |
| ADR 0007 pressure distinction | §4/§9 | ADR 0007/0016, error model | AR-P0-12 |

## 11. P0 verification specification

All rows are **planned**. Retain per run: build/version, topology and seeds, certificate/credential/policy fixtures, committed policy revisions/digests, current-revision evidence receipts and local monotonic expiry events, request/idempotency IDs, authorization and audit events, Raft committed/applied indices, range/snapshot checksums, fault trace, and packet logs redacted of secrets/values. Pass threshold: 100 deterministic repetitions for each required packaging/topology plus bounded seeded faults with zero safety-oracle failure. A revocation propagation run passes only if no successful protected operation uses a superseded bundle after the five-second local evidence window that was already running when the newer policy committed.

| ID | Scenario and injection boundary | Oracle | Required topology/mode |
| --- | --- | --- | --- |
| AR-P0-01 | Namespace, prefix/span endpoints, empty keys, unbounded ends, and action combinations for point calls, scans, and batches. | Every requested key/span is authorized in full; no partial batch proposal/effect or boundary bypass. | gRPC, RF=3 with mTLS. |
| AR-P0-02 | Split fence and move/reconfiguration before/during/after request; same logical grant over child ranges. | Grant neither widens nor narrows because range ID changes; routed PEP sees same logical resource. | RF=3 split/move faults. |
| AR-P0-03 | Valid node certificate not assigned to target range attempts vote, replication, snapshot serve/install; stale assigned replica catches up. | Unassigned traffic is denied/audited; valid assigned catch-up is not blanket-dropped due to routing staleness. | RF=3 real peer mTLS. |
| AR-P0-04 | Client credential invokes each admin method/resource and attempts policy/restore/backup escalation. | Separate scoped admin authorization is enforced and logged; no client grant authorizes admin work. | Standalone and embedded distributed. |
| AR-P0-05 | Commit allow→deny/revoke policy revisions immediately before and after a quorum-confirmed current-revision receipt; delay/drop push and refresh, change metadata leader, partition, and restart the PEP. | Every PEP invalidates on a newer revision or expires its local evidence window; no protected operation succeeds beyond the candidate bound, and uncertainty fails closed. | RF=3 plus policy metadata and monotonic-clock fault hooks. |
| AR-P0-06 | Issuer/credential-key rotation, expired/foreign credential, canonical subject preservation, and mixed N/N+1 policy schema. | Valid new credential maps to same subject; invalid/foreign credentials fail; common floor prevents unsafe interpretation. | N/N+1, standalone/mixed packaging. |
| AR-P0-07 | Audit under allow/deny/replay-denial and malformed credential; inspect telemetry/logs. | Required fields exist; values, bearer material, full credentials, and retained result are absent. | gRPC/audit sink. |
| AR-P0-08 | Commit mutation, then revoke permission/disable principal before retry same identity; retry as original, rotated credential same subject, and different subject. | Only currently authorized same canonical subject obtains original result; denial conceals existence and creates no new effect; audit correlates policy revisions. | RF=3 with real state machine. |
| AR-P0-09 | Crash/leader change after original apply and before retry authorization/result release; policy revision races. | Exactly one committed effect; authorize-before-release remains deterministic; denied request is never proposed. | RF=3 process-kill hooks. |
| AR-P0-10 | Same idempotency identity with changed fingerprint before/after authorization change and after A3 retention boundary fixture. | Conflict remains `IDEMPOTENCY_CONFLICT`; absence follows A3 selected explicit outcome, never new application. | RF=3; requires A3 harness integration. |
| AR-P0-11 | Snapshot/install/restart/split handoff with retained principal binding; revoke before retry to either child. | Exactly one successor resolves record; current authorization gate is applied; no cross-child leak or new effect. | RF=3 split/snapshot fault campaign. |
| AR-P0-12 | Fill retained-proof capacity while policy service is delayed and client traffic is overloaded. | Proof pressure remains distinct from temporary policy/admission unavailability and permanent invalid input; no proof deletion or unsafe retry. | RF=3; joint ADR 0007/0016 harness. |

## 12. Implementation plan

1. Assign security/API and state-machine implementation owners plus an independent Gate-B evidence assessor; the Gate-A selection is already complete.
2. Specify canonical identity and credential claims, namespace/span/prefix encoding, policy grammar, bundle digest, revision sequencing, and issuer/key lifecycle.
3. Implement metadata policy records and a verified PEP with complete-operation authorization before forwarding/proposal/scan execution.
4. Implement bounded policy bundle push/fetch, quorum-confirmed current-revision evidence, local monotonic five-second expiry, revocation flow, metrics, and redacted audit sink.
5. Implement separately scoped administrative policy/issuer/audit operations without granting peers or clients a control-plane bypass.
6. In A3, bind retained idempotency records to canonical principal/resource/action/policy revision and implement authorize-before-result release across apply, GC, snapshot, restart, and split.
7. Update the remaining implementation-source impacts in §9, implement AR-P0-01 through AR-P0-12, and retain reproducible artifacts.
8. Obtain independent Gate-B evidence assessment. Only an explicit approval after every required P0 row passes may request ADR status/release-block changes.

## 13. Evidence ledger

| Evidence ID | State | Artifact location | Environment / execution date | Result | Owner | Reviewer |
| --- | --- | --- | --- | --- | --- | --- |
| AR-P0-01 through AR-P0-12 | `planned` | To be assigned under retained CI/security evidence store | Not executed | No result; not Gate-B evidence | Unassigned implementation/evidence owner | Unassigned independent Gate-B evidence assessor |
| Policy threat model and privacy review | `planned` | To be assigned | Not executed | No result | Unassigned security/API owner | Named security owner |
| Revocation/rotation rehearsal | `planned` | To be assigned | Not executed | No result | Unassigned | Independent evidence assessor |
| A3 durable replay/split evidence | `planned` | To be assigned | Not executed | No result | Unassigned state-machine owner | Independent evidence assessor |
| N/N+1 compatibility fixtures | `planned` | To be assigned | Not executed | No result | Unassigned | Client-contract owner |

Gate-B aggregation rule: both owning ADRs remain ineligible until every applicable P0 scenario for their selected scope is `passing`, or an independently approved `not-applicable` rationale exists. Any `planned`, `implemented`, or `quarantined` scenario retains the ADR's Proposed status and release block.

## 14. Disposition

**Gate-A decision complete.** Select metadata-versioned logical-resource policy, signed canonical identity credentials from a cluster-trusted issuer (normally operator-controlled cluster CA/issuer, with an explicitly trusted external issuer permitted; no enterprise identity provider required), a proposed five-second fail-closed policy-propagation bound, separate peer/admin authorization, and authorize-before-release of a retained idempotency result. This is an approved design with planned evidence only. ADR 0008 and ADR 0007 remain Proposed, and their existing release-impact statements remain unchanged until Gate B.
