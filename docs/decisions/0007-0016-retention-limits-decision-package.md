# Decision package 0007/0016: Retention, limits, and admission

> **Current disposition: Gate-A decision complete**, with one design gap (client-session identity lifecycle) closed as a condition of sign-off. This package does not change either owning ADR: ADR 0007 and ADR 0016 remain **Proposed**, and their release blockers and API/durable-format contracts remain unchanged. Every evidence row below is `planned`; no numeric limit is accepted or claimed accepted.

## 1. Decision identity

| Field | Value |
| --- | --- |
| ADRs covered | [ADR 0007](../adr/0007-idempotency-retention-and-garbage-collection.md), [ADR 0016](../adr/0016-resource-limits-and-admission-contract.md) |
| Package owner | Project owner/maintainer |
| Required Gate-A approvers | Project owner/maintainer, applying distributed-systems and API-contract judgment directly rather than through separate named enterprise roles |
| Independent Gate-A reviewer | This review chain (see [review 018](../reviews/018-independent-gate-a-review-and-chain-closure.md) and its follow-on) — did not author this package and is not the decision owner |
| Date | 2026-08-31 (revised) |
| Gate | Gate-A decision complete |
| Evidence state | All P0 and performance evidence is `planned` |

This paired package follows the A3 coupling in [review 015](../reviews/015-proposed-adr-acceptance-program.md): ADR 0007 owns retained-proof safety, while ADR 0016 owns command and admission bounds. Neither may relabel the other’s condition.

## 2. Blocked claim

The following claims remain blocked: distributed mutation implementation; a stable retry/retained-proof guarantee; production-readiness claims for distributed writes; and stable client/internal message limits and rejection semantics. Prototype caps and prototype idempotency behavior remain non-production and non-contractual.

## 3. Preserved current behavior

Until Gate B, the owning ADRs remain authoritative: mutations require an idempotency key, retries are only qualified by an unresolved retained horizon, and no implementation may silently treat an uncertain old retry as a new mutation. Client and peer commands must ultimately be bounded before proposal, but no number, configuration surface, permanent-limit reason, retention period, or horizon is stable. `RETRY_LATER` remains reserved for genuinely temporary pressure; it is not permission to discard retained proof or to reclassify a permanent invalid request.

## 4. Dependencies

- ADR 0008 must jointly approve the replay-after-revocation rule. This package’s recommended rule is conditional on that decision and cannot bypass current authorization.
- ADR 0012's Gate-A-selected Proposed transition/publication model must remain compatible with the split-fence handoff below; this package does not independently select or accept ADR 0012 semantics.
- ADR 0013 must consume the selected admission and queue-accounting assumptions before making I/O-isolation claims.
- The compatibility plan’s protocol-floor and durable-format rules govern rollout, restore, downgrade, and recovery-tool support.
- The reference deployment and measured amplification program are prerequisites to selecting numerical values. They are not substitutes for the safety protocol.

## 5. Non-negotiable constraints

The recommended design must preserve every invariant in ADRs 0007 and 0016:

1. A same retained identity and fingerprint returns its stored result exactly once logically; a differing fingerprint is rejected.
2. Once proof is no longer retained, the server returns an explicit deterministic post-expiry result and never guesses or re-applies the request.
3. GC state, deletion, durable result metadata, and state-machine application are replicated, recoverable, and crash-atomic.
4. At a split fence, exactly one child can resolve every still-retained identity for an inherited key.
5. Retained-proof pressure remains visible and conservative, distinct from temporary admission pressure and permanent request-shape violations.
6. No client-controlled input produces an unbounded decoded object, Raft entry, response, snapshot chunk, or peer envelope; all applicable checks occur before proposal or unbounded allocation.
7. Atomic batches are entirely rejected before proposal or entirely applied; total-byte accounting cannot be evaded by individually valid fields.
8. Mixed versions use an effective limit compatible with every eligible voter and recovery path; changes never make committed data unrecoverable or reinterpret existing state.
9. Rejections preserve atomicity, consistency, and durability. Advice to split work is emitted only when it preserves the original operation’s semantics.
10. A client's session identifier is durable across process/connection restarts for as long as the client wants retry safety; the server never assumes a session identifier is ephemeral or connection-scoped.

## 6. Alternatives

| Candidate | Benefits | Rejected or unresolved tradeoff |
| --- | --- | --- |
| Infinite idempotency-result retention | Simple replay story. | Unbounded disk, snapshot, and split amplification; no pressure policy. Reject. |
| Pure wall-clock expiry at each server | Familiar client workflow. | Requires clock/freshness assumptions, has boundary disagreement and restart issues, and does not itself make deletion replicated. Reject. |
| Opaque token table with local TTL GC | Small implementation surface. | Local TTL cannot provide deterministic recovery, split, or post-expiry behavior. Reject. |
| **Recommended: replicated session/sequence ledger with replicated floor and tombstones** | Client-clock-independent, deterministic expiry, recoverable GC, explicit pressure behavior. | Requires session sequencing, ledger metadata, and an explicit client retry contract. |
| Fixed compile-time limits | Easy enforcement. | Cannot be tuned from measured deployment evidence or rolled out explicitly. Retain only as implementation safety ceilings, not the selected external policy. |
| Per-node mutable limits | Operationally convenient. | Nodes can disagree about safe commands and recovery. Reject for correctness-relevant limits. |
| **Recommended: committed, versioned cluster limit profile plus local stricter temporary admission policy** | One durable cluster interpretation; safe effective minimum during rollout; permits temporary local protection without relaxing correctness. | Requires profile rollout and profile-aware diagnostics. |
| One generic overload error for all limits | Minimal error surface. | Hides caller-correctable invalid input and proof-endangering retention pressure. Reject. |

## 7. Decision criteria

Gate A must score the candidate against: deterministic replay safety across crash, restore, leader change, and split; no client wall-clock dependency; resistance to idle or malicious identity growth; pre-allocation and pre-proposal resource bounding; measured encoded/log/WAL/state/snapshot amplification; fairness under hot-range load; compatible mixed-version and recovery behavior; operable telemetry and operator response; authorization-safe replay; and clear client correction/retry behavior. Numerical values may be selected only from reproducible reference-deployment measurements, including worst-case metadata and framing expansion. No unmeasured hardware-derived number is a contract.

## 8. Selected direction

**Gate-A selected direction:** use a replicated, range-local session/sequence result ledger and a versioned committed cluster limit profile.

### Retention and GC protocol

- A mutation identity is `(authorization/idempotency scope, opaque client session identifier, monotonically increasing sequence)`. **The client session identifier must be caller-generated and durable across process/connection restarts** — an SDK that mints a fresh session identifier on every reconnect breaks retry safety for exactly the case idempotency exists to protect: a client that crashes or loses its connection mid-retry can never learn whether an in-flight mutation committed, because a new session can't resolve an old one's retained result. This is a required client-contract element of this package, not an implementation detail left to each SDK; the SDK guidance and any client library this project ships must generate the session identifier once (e.g., at first use, persisted locally) and reuse it across reconnects for the lifetime it wants retry safety to hold. The scope binding and Gate-A-selected current-authorization replay rule are jointly defined with ADR 0008.
- The replicated entry stores a canonical semantic fingerprint, deterministic result/error representation, applied index, and sequence metadata. Routing hints and transport-only fields are excluded from the fingerprint; every semantic field, including batch order, predicates, and idempotency identity, is included.
- For an existing identity, an equal fingerprint returns the durable original result; a different fingerprint returns `IDEMPOTENCY_CONFLICT`. A sequence already below the durable retention floor, or otherwise known to have had its proof retired, returns the proposed explicit `IDEMPOTENCY_EXPIRED` outcome and is never proposed as a new mutation.
- Each scope has replicated high-water and retention-floor/tombstone state. A new sequence must be strictly above the high-water; a retained sequence resolves from its result record. Thus a gap or compacted sequence cannot later become a new logical mutation.
- GC is a normal replicated control transition that advances a per-scope floor only under the selected retained-horizon policy. The same state-machine atomic write persists the floor/tombstone, allowed result-record deletions, GC progress, and any affected response metadata. The exact horizon policy and its values remain to be selected from evidence; this package selects the **mechanism**, not a duration or count.
- Retained proof and all session tombstones required to prevent reuse are serialized in snapshots and validated on installation/recovery. A split checkpoint partitions each retained record by the mutation’s single-range key; the appropriate child owns it after the fence. The parent retains redirect/tombstone information until its normal lifecycle cleanup cannot affect retry routing.
- On proof-endangering ledger pressure or non-advancing GC, the range stops admitting new idempotent mutations under a distinct proposed `IDEMPOTENCY_RETENTION_PRESSURE` condition, preserving existing proof and allowing safe replay/diagnostics where possible. It does not delete proof early, return ordinary overload for the condition, or call a valid command permanently malformed.
- The recommended joint authorization rule is to evaluate current authorization before disclosing a retained outcome; a current denial returns the accepted denial outcome, emits an auditable replay-denial event, and never creates a new effect. Gate A for this package cannot approve that rule until ADR 0008’s owner and reviewer approve it jointly.

### Limit and admission protocol

- Define a versioned `ResourceLimitProfile` committed through the metadata quorum. It contains the exact external and internal encoded-byte/count limits, measurement versions, and associated feature/protocol floor. This package deliberately leaves every value unset.
- Enforce a fixed parser/allocation safety ceiling before length-driven allocation; enforce encoded request, field, operation-count, and aggregate command limits at ingress before proposal; recheck canonical Raft-entry bytes before append; bound peer envelopes/control messages and snapshot chunks before allocation; and enforce response/page byte limits while building scans.
- Account for encoded rather than only logical bytes at every boundary, including framing, internal namespace encoding, predicates, idempotency identity/fingerprint/result metadata, response headers, and compression/decompression expansion. A limit profile records its measurement version so upgrades do not silently change what a number means.
- A node may apply a stricter local **temporary admission** policy for its own finite queues, memory, disk-watermark, or I/O health, but it may not admit a request above the committed correctness limit. The compatibility effective limit is the lowest decodable, persistable, applicable limit among eligible voters, required recovery tooling, and the committed profile.
- Recommend additive permanent reason `RESOURCE_LIMIT_EXCEEDED` with gRPC `INVALID_ARGUMENT` and machine-readable dimension/measurement metadata; unchanged input must not be retried. This is a proposed future API change, not a present stable reason. Temporary pressure uses `RETRY_LATER`; retained-proof pressure uses the separately proposed retention condition. Guidance to split a request is present only for a documented operation whose atomicity and semantics survive the split.

Gate A approved this whole direction; any material redesign requires a new reviewed package revision. A selected design without implementation and passing evidence does not authorize ADR acceptance.

## 9. Contract effects

| Area | Selected-direction implementation effect |
| --- | --- |
| Architecture | Update key-model, split, storage/recovery, replication, storage-layout, operations/SLO, and security ownership text to name the session ledger, GC transition, profile accounting, and pressure separation. |
| Client API/protobuf | Add or clarify session/sequence identity and post-expiry outcome; expose profile/version and limit diagnostics only after compatibility review. Preserve unstable status until wire details are selected. |
| Peer/wire protocol | Version and bound command, envelope, append-batch, control-message, and snapshot-chunk encodings before allocation. |
| Durable state | Versioned ledger records, high-water/floor tombstones, GC transition markers, profile identity, and measurement version in metadata and snapshots. |
| Error model | Add proposed post-expiry, permanent-limit, and retained-proof-pressure distinctions without changing `RETRY_LATER`’s temporary-only meaning. |
| Compatibility/migration | Dual-read/write or feature-floor rollout for ledger/profile formats; lowest safe effective limit during mixed versions; no profile lowering that makes existing state unreadable; rollback before irreversible floor finalization. |
| Recovery/rollback | Snapshot manifests identify ledger/profile format; install verifies them before service; recovery replays GC and user entries through the atomic apply path; rollback retains tools able to decode retained snapshots. |
| Operations/observability | Per-range retained records/bytes, floor/high-water movement, GC backlog/age, rejected-new-work reason, profile/version/effective limit, boundary rejections, allocation denials, queue/disk pressure, amplification, and split-handoff counters. |

## 10. Invariant trace

| ADR item or invariant | Selected design section | Affected source document | Test/evidence ID |
| --- | --- | --- | --- |
| 0007 direction 1–3; replay/conflict/expiry | §8 retention protocol | architecture/01; api/client-v1.proto; api/error-model | RLP-P0-01, RLP-P0-02 |
| 0007 direction 4–5; replicated crash-atomic GC | §8 retention protocol | architecture/05; testing/fault-injection-plan | RLP-P0-03 |
| 0007 direction 6; proof pressure distinction | §8 retention and limits | api/error-model; architecture/12 | RLP-P0-04, RLP-P0-10 |
| 0007 direction 7–8; snapshot/recovery/split ownership | §8 retention protocol | architecture/04; architecture/05 | RLP-P0-05, RLP-P0-06 |
| 0007 direction 9–10; evolution and authorization | §4, §8, §9 | testing/compatibility-plan; ADR 0008 | RLP-P0-07, RLP-P0-08 |
| 0016 decision 1–6; bounded ingress and enforcement layers | §8 limits protocol | api/client-v1.proto; api/internal-raft-v1.proto; architecture/01 | RLP-P0-09 |
| 0016 decision 7, 11–12; rejection and pressure classes | §8 limits protocol | api/error-model; correctness-matrix | RLP-P0-10 |
| 0016 decision 8–10; amplification/profile/rollout | §7–9 | architecture/05; compatibility-plan; performance-methodology | RLP-P0-11, RLP-P0-12 |
| 0016 invariants: no unbounded allocation; all-or-nothing; aggregate bounds | §5, §8 | architecture/01; fault-injection-plan | RLP-P0-09 |
| 0016 invariants: compatible formats and semantics-safe splitting | §8–9 | compatibility-plan; api/error-model | RLP-P0-12, RLP-P0-10 |

## 11. P0 verification specification

All scenarios require a seeded RF=3 topology unless stated otherwise; retained artifacts include binary and harness versions, profile/format version, topology, configuration, seed, request IDs, canonical command bytes, committed/applied indices, ledger/profile snapshots, checksums, logs, metrics, traces, and failure disks when applicable. “Pass” means every stated oracle holds for the required repetitions defined by the eventual test program; no threshold is yet accepted.

| ID | Scenario and injection boundary | Oracle | Required mode/topology | State |
| --- | --- | --- | --- | --- |
| RLP-P0-01 | Same identity/fingerprint retry; changed fingerprint; sequence gaps and floor boundary | One durable result for equal fingerprint; conflict for changed fingerprint; expired/gapped proof never becomes new work | RF=3 gRPC | planned |
| RLP-P0-02 | Retry immediately before, at, and after selected floor advancement | Stable retained result before retirement and explicit post-expiry outcome afterward | RF=3 | planned |
| RLP-P0-03 | Kill/power-loss before and after GC proposal, apply batch, result deletion, and restart | No premature deletion, resurrection, duplicate effect, or applied-index/state disagreement | RF=3 with storage fault hooks | planned |
| RLP-P0-04 | Fill ledger while GC is stalled and general admission load varies | Proof remains intact; retained-proof pressure is distinct from temporary and permanent conditions | RF=3 with disk/queue pressure | planned |
| RLP-P0-05 | Snapshot create/transfer/install/recover around high-water and floor | Installed/recovered ledger gives exactly the same replay/expiry result | RF=3 | planned |
| RLP-P0-06 | Split fence, child bootstrap, directory publication, retry through parent/either child, parent cleanup | Exactly one correct successor resolves each retained key identity | RF=3 split topology | planned |
| RLP-P0-07 | Mixed ledger/profile format rollout, downgrade before finalization, restore from prior format | Effective behavior stays decodable and safe; older binary fails closed at an unsupported floor | mixed-version RF=3 | planned |
| RLP-P0-08 | Permission revoked after commit and before retry | Current authorization/replay rule is deterministic, audited, and produces no new effect | RF=3 with mTLS/policy harness | planned |
| RLP-P0-09 | One-below/exact/one-above each external/internal encoded and aggregate bound; framing/compression expansion | Oversize is rejected before proposal/allocation; exact input remains bounded; no partial batch effect | gRPC plus peer/snapshot harness | planned |
| RLP-P0-10 | Temporary queue pressure, permanent oversize, and retained-proof pressure | Three explicit, observable outcomes; no unchanged permanent retry or unsafe split guidance | gRPC RF=3 | planned |
| RLP-P0-11 | Near-bound sustained load plus hot-range traffic and cold heartbeat/read traffic | Bounded accounting, amplification and tail measurements retained; cold control path remains observable | RF=3 shared peer path | planned |
| RLP-P0-12 | Lower profile and mixed-version recovery/snapshot/restore | No committed command or restored state exceeds any eligible decoder/persister/recovery capability | mixed-version RF=3 | planned |
| RLP-P0-13 | Client crashes/reconnects mid-retry using a persisted session identifier vs. a freshly generated one | A durable, reused session identifier resolves the original result; a fresh session identifier cannot resolve it, demonstrating why session durability is a client-contract requirement, not optional | RF=3 with client-restart harness | planned |

## 12. Implementation plan

1. Specify canonical semantic command encoding and fingerprint fixtures, then implement range-local ledger lookup and atomic apply records.
2. Implement replicated GC transitions, floor/high-water validation, snapshot serialization/validation, and split extraction/handoff before enabling mutation admission.
3. Add authorization replay hook and audit event behind the jointly reviewed ADR 0008 rule.
4. Define profile schema and measurement-version codec; implement bounded streaming decode, canonical-byte accounting, ingress/proposal/peer/snapshot/response checks, and profile-effective-limit computation.
5. Implement distinct diagnostics, metrics, and operator alarms without treating any provisional reason/value as stable.
6. Build deterministic fault hooks and P0 harnesses, retain artifacts, complete mixed-version/recovery/performance campaigns, then request an independent Gate-B evidence assessment.

## 13. Evidence ledger

| Evidence ID | State | Artifact location | Environment | Execution date/result | Owner | Reviewer |
| --- | --- | --- | --- | --- | --- | --- |
| RLP-P0-01 through RLP-P0-08 | planned | To be retained under the test-results repository/path selected by the program | RF=3, exact topology pending | Not executed | To be named | Unassigned |
| RLP-P0-09 through RLP-P0-10 | planned | To be retained with API/admission harness artifacts | gRPC, peer, and allocation harness pending | Not executed | To be named | Unassigned |
| RLP-P0-11 | planned | To be retained with benchmark raw data, configs, and analysis scripts | Reference deployment pending | Not executed | To be named | Unassigned |
| RLP-P0-12 | planned | To be retained with upgrade/restore fixtures and traces | Mixed-version RF=3 pending | Not executed | To be named | Unassigned |
| RLP-P0-13 | planned | To be retained with persisted client-session and restart-harness artifacts | RF=3 client restart/reconnect harness pending | Not executed | To be named | Unassigned |

Gate B is ineligible unless every required P0 row is `passing` or has an independently approved `not-applicable` rationale, with the retained artifacts required by review 015. A planned harness or an unretained success is not evidence.

## 14. Disposition

**Gate-A decision complete.** The replicated session/sequence ledger plus committed versioned limit-profile direction is approved, conditioned on the client-session-durability requirement in §5/§8 above being carried into any SDK guidance and implementation. Do not mark ADR 0007 or ADR 0016 Accepted, do not clear their blockers, do not publish numeric limits, and do not freeze API/error/durable-format changes until Gate B evidence passes.
