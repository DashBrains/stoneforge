# Decision package 0014: Staleness time model

> **Current disposition: Gate-A decision complete.** This package does not change ADR 0014, its Proposed status, the release blocker, protobuf fields, or any freshness claim. Every evidence row is `planned`; no time, clock-skew, network-delay, or age-limit number is accepted or claimed accepted.

## 1. Decision identity

| Field | Value |
| --- | --- |
| ADR covered | [ADR 0014](../adr/0014-bounded-staleness-time-model.md) |
| Package owner | Project owner/maintainer |
| Required Gate-A approvers | Project owner/maintainer, applying distributed-systems and API-contract judgment directly rather than through separate named roles |
| Independent Gate-A reviewer | This review chain (see [review 018](../reviews/018-independent-gate-a-review-and-chain-closure.md) and its follow-on) — did not author this package and is not the decision owner |
| Date | 2026-08-31 (revised) |
| Gate | Gate-A decision complete |
| Evidence state | All P0 evidence is `planned` |

## 2. Blocked claim

`BOUNDED_STALENESS.max_age_ms`, `max_index_lag`, and `ResponseHeader.observed_age_ms` remain non-final. The system cannot claim that these fields state actual wall-clock age of a returned value, nor can it publish a stable admission/rejection or `STALE` metadata contract, until Gate B verifies the selected model.

## 3. Preserved current behavior

`LINEARIZABLE` remains clock-independent and requires ReadIndex/quorum confirmation followed by local apply through the safe index. `SERIALIZABLE` remains leader-served committed state. A `BOUNDED_STALENESS` request is served only if a replica can prove the eventual selected contract; otherwise it is rejected without silently weakening to `STALE`. `STALE` remains a self-consistent local applied snapshot with no freshness or real-time guarantee. The current scalar protobuf fields remain design sketches, not proof that a zero value is meaningful or that age measures a value’s wall-clock age.

## 4. Dependencies

- The client protobuf and error model require a joint API-contract review before fields, presence semantics, response metadata, or reason tokens can stabilize.
- Raft replication and membership must expose authenticated current-leader/term/commit evidence to the read path; this package does not alter their authority model.
- Storage/recovery must fence stale evidence across restart and snapshot installation. Monotonic-clock observations are process-local and must not be persisted as wall-clock timestamps.
- ADR 0015 depends on this package only if it chooses timestamp/validity-interval freshness; the recommended local-evidence model provides no cross-node clock authority for bootstrap artifacts.
- Compatibility and test plans govern any rename, optional-field addition, or changed interpretation before API stabilization.

## 5. Non-negotiable constraints

1. `LINEARIZABLE` reads remain independent of clock correctness and never inherit a weaker staleness shortcut.
2. A bounded request is admitted only with proof of every requested nonzero bound; inability to prove a bound rejects rather than weakens consistency.
3. The contract must name the observation event, authority, local clock, age formula, index reference, partition behavior, restart behavior, and response metadata.
4. A local elapsed interval must not be presented as actual value age unless timestamp origin, skew, delay, uncertainty, and conservative failure behavior are separately proven.
5. Leadership, assignment, descriptor, and term changes invalidate evidence that is no longer attributable to a current eligible source.
6. `STALE` cannot acquire a freshness guarantee merely because the response has an age-looking field.
7. Zero/absent fields, combined bounds, rejection behavior, and compatibility must be explicit and testable.

## 6. Alternatives

| Candidate | Benefits | Rejected or unresolved tradeoff |
| --- | --- | --- |
| Treat local elapsed replication time as actual value age | Simple apparent API. | False real-time claim; does not account for time before local receipt or remote clock uncertainty. Reject. |
| Cross-node value timestamp/safe-time model | Can express actual value-age under a rigorous trusted-time model. | Requires selected timestamp origin, clock synchronization/skew, network delay, uncertainty, safe-time, and failure assumptions that do not exist. Defer, not selected. |
| Index-only replica reads with no age expiration | Avoids clocks. | A partitioned replica can retain indefinitely old leader knowledge; does not meet the exposed age-shaped contract. Reject. |
| Always route bounded reads to leader | Simplifies proof. | Removes the replica-serving purpose and leaves `observed_age_ms` semantics unresolved. Reject. |
| **Recommended: local monotonic replication-evidence-age model** | Clock-independent across nodes; conservative expiry after lost contact; precisely names the weaker claim. | Measures age of qualifying evidence, not age of the returned value; index lag is relative to that evidence point. |

## 7. Decision criteria

The decision must be judged on truthfulness of the client-visible claim, conservative behavior during partitions and stale leadership knowledge, no cross-node clock dependency, deterministic restart/term-change handling, ability to combine age and index bounds, implementation and observability cost, compatibility before API stabilization, and testability with delayed heartbeats and apply lag. A stronger actual-value-age model may only supersede this direction after it supplies measured/skew-bounded clock and delay evidence; no such number or assumption is selected here.

## 8. Selected direction

**Gate-A selected direction:** define `BOUNDED_STALENESS` as **local monotonic replication-evidence age**, not actual value age or safe time.

### Evidence and admission model

A qualifying evidence record `E` is established only when an assigned replica receives authenticated Raft leader/commit evidence for the current descriptor and term, captures its **local monotonic receipt instant**, and records the advertised committed index and term. The replica must invalidate `E` if its descriptor assignment changes, it restarts, snapshot installation changes the applicable state, the known leader/term is superseded, or it cannot establish that the evidence source remains eligible under the current configuration.

For a request served at local monotonic instant `now`, define:

- `evidence_age = now - E.receipt_monotonic`;
- `evidence_commit_index = E.committed_index`; and
- `index_lag = max(0, evidence_commit_index - local_applied_index)`.

The replica admits `BOUNDED_STALENESS` only when it has valid `E`, it has applied a self-consistent local state, its age bound is satisfied, and every nonzero requested index-lag bound is satisfied. It reports the rounded, nonnegative local `evidence_age` as the proposed meaning of `observed_age_ms`, along with the applied and evidence-commit indices needed to interpret it.

The recommended bounded-mode request rule is deliberately conservative: `max_age_ms` must be nonzero, while `max_index_lag` is optional; zero for `max_index_lag` means that dimension is unspecified. This prevents an index-only request from using indefinitely old evidence after a partition. When an index bound is nonzero, age and index requirements are conjunctive. An absent/zero age is invalid for `BOUNDED_STALENESS`, not a request for unlimited age. These are proposed semantics for an unstable API, not accepted wire behavior.

The age starts on **local receipt** of qualifying evidence. It includes time since that receipt, including local scheduling and post-receipt apply waiting; it does not measure the time before receipt, network transit delay, remote leader scheduling delay, or the age of a source value. Therefore the API documentation must call it replication-evidence age and must not describe it as “value age,” “data age,” or a wall-clock freshness SLO.

On a partition, delayed heartbeat, unavailable leader knowledge, expired evidence-age bound, invalidated term, or inability to catch local apply up to the requested index relation, the server returns the proposed `STALE_READ_UNAVAILABLE` result. It does not route to a weaker consistency mode without explicit client intent. A fresh evidence record from a new valid term replaces prior evidence; a process restart begins with no valid record and cannot serve bounded reads until new qualifying evidence arrives.

### `STALE` and API evolution

`STALE` continues to be locally self-consistent with no admission freshness requirement. The selected direction permits evidence metadata **only when valid evidence exists**, clearly labelled as replication-evidence age; it must otherwise omit the measurement rather than emit an ambiguous zero. Because the current proto3 scalar cannot represent absence, the proposed future contract is an optional age field or a `FreshnessEvidence` message with an explicit `kind` and evidence-commit index. This is a planned compatibility change, not an edit to the existing protobuf.

Before API stabilization, Gate A should rename documentation and typed metadata from generic `observed_age_ms` to an evidence-specific name where compatible, or retain the field number only with an unambiguous comment and `kind=REPLICATION_EVIDENCE`. Existing clients must never infer a real-time guarantee from a missing/zero/unrecognized field. A future safe-time/value-age mode requires a new explicit evidence kind and cannot silently redefine this one.

## 9. Contract effects

| Area | Selected-direction implementation effect |
| --- | --- |
| Architecture | Update architecture/01 to distinguish local replication-evidence age from value age; document term/assignment/restart invalidation and conjunction formula. |
| Client API/protobuf | Clarify bounded-mode age requirement and index-bound meaning; add presence/evidence-kind metadata before stabilization if selected; preserve backward-safe unknown-field behavior. |
| Error model | Confirm proposed `STALE_READ_UNAVAILABLE` use for proof failure, with metadata limited to safe diagnostic evidence; no automatic consistency downgrade. |
| Raft/read implementation | Capture evidence only at the authenticated leader/commit receive boundary; maintain term/descriptor/configuration linkage; check local apply before serving. |
| Durable state/recovery | Do not persist local monotonic instants as transferable timestamps. Clear evidence on restart/snapshot-install and reacquire it from live qualified traffic. |
| Compatibility/migration | Stage additive metadata and dual documentation during the compatible API window. Do not repurpose the field into a real-time age promise; use a new evidence kind for any future safe-time model. |
| Operations/observability | Emit serving mode, evidence kind, evidence age, evidence commit index, local applied index, rejection cause, invalidation cause, leader term, descriptor generation, and evidence-refresh rate. |
| ADR 0015 | If bootstrap selects time-based artifact validity, it must separately provide clock/skew/delay assumptions; this local-only model does not satisfy that requirement. |

## 10. Invariant trace

| ADR item or invariant | Selected design section | Affected source document | Test/evidence ID |
| --- | --- | --- | --- |
| 0014 model choice and exact event/clock | §8 evidence model | architecture/01; api/client-v1.proto | STM-P0-01 |
| 0014 `STALE` scope and metadata | §8 `STALE` and API evolution | architecture/01; api/client-v1.proto | STM-P0-02 |
| 0014 network/app delay treatment | §8 evidence model | architecture/01; api/error-model | STM-P0-03 |
| 0014 stale/unknown commit knowledge and partition | §8 evidence model | testing/correctness-matrix; fault-injection-plan | STM-P0-04 |
| 0014 `max_index_lag`, conjunction, zero/absent semantics | §8 evidence model | api/client-v1.proto; error-model | STM-P0-05 |
| 0014 restart and leadership change | §4, §8–9 | architecture/05; fault-injection-plan | STM-P0-06 |
| 0014 compatibility if fields change | §8–9 | compatibility-plan; client-v1.proto | STM-P0-07 |
| Preserved linearizable clock independence and reject-not-weaken rule | §3, §5, §8 | architecture/01; correctness-matrix | STM-P0-08 |

## 11. P0 verification specification

All scenarios require retained harness and binary versions, topology/configuration, seed, monotonic event trace, leader term/configuration/descriptor records, evidence records, request/response metadata, committed and applied indices, logs, metrics, and checksums. “Pass” means every oracle holds through the repetitions selected by the implementation test program; no numeric clock, delay, or age threshold is accepted in this package.

| ID | Scenario and injection boundary | Oracle | Required mode/topology | State |
| --- | --- | --- | --- | --- |
| STM-P0-01 | Deliver qualifying leader/commit evidence; serve at controlled local monotonic instants | Reported evidence age equals the trace-defined local elapsed interval and never claims value age | RF=3 with controllable monotonic clock | planned |
| STM-P0-02 | `STALE` response with valid evidence, no evidence, and expired evidence | `STALE` remains self-consistent; metadata is present only under the selected explicit evidence rule and conveys no freshness guarantee | RF=3 | planned |
| STM-P0-03 | Delay before receipt, delay local apply, and delay response scheduling | Admission/metadata follow local-receipt formula; unmeasured network/source delay is not represented as value age | RF=3 network proxy | planned |
| STM-P0-04 | Partition a follower, advance leader commit, delay/stop heartbeats, and request bounds | Valid-age evidence expires conservatively; stale/unknown leader knowledge cannot satisfy bounded admission | RF=3 partition harness | planned |
| STM-P0-05 | Age only, age plus index, zero index, zero/absent age, and boundary equality | Nonzero requested bounds are conjunctive; bounded mode rejects invalid/no-age input and proof failures without downgrade | gRPC RF=3 | planned |
| STM-P0-06 | Leader transfer, term change, descriptor reassignment, restart, and snapshot install around read | Old evidence is invalidated; no bounded read until qualified current evidence is reacquired | RF=3 with process/storage faults | planned |
| STM-P0-07 | Client/server mixed versions with unknown/missing evidence metadata | Old/new participants fail safely or use documented compatible behavior; no client infers real-time freshness from unknown data | mixed-version RF=3 | planned |
| STM-P0-08 | Concurrent bounded, stale, serializable, and linearizable reads during apply lag/churn | Each response obeys its own mode; linearizable path remains ReadIndex/quorum based; no mode silently weakens | RF=3 | planned |

## 12. Implementation plan

1. Define a read-path evidence record keyed by range/descriptor, current term, source identity, evidence commit index, and process-local monotonic receipt instant.
2. Wire authenticated leader/commit receipt to update the record only after membership/term validation; wire descriptor/term/restart/snapshot transitions to invalidate it.
3. Implement the proposed admission formula and separate `STALE` serving path; retain diagnostic reasons without publishing unstable field names or guarantees.
4. Propose additive presence/evidence-kind protobuf shape and compatibility rollout, then update architecture/API/error documentation as reviewed implementation follow-on work, retaining Proposed/non-final status until Gate B.
5. Build deterministic monotonic-clock, network-delay, partition, apply-lag, restart, leadership-change, snapshot, and mixed-version harnesses for all P0 rows.
6. Retain reproducible artifacts, obtain an independent Gate-B evidence assessment, and only then request an ADR-status decision.

## 13. Evidence ledger

| Evidence ID | State | Artifact location | Environment | Execution date/result | Owner | Reviewer |
| --- | --- | --- | --- | --- | --- | --- |
| STM-P0-01 through STM-P0-06 | planned | To be retained under the test-results repository/path selected by the program | RF=3 with deterministic clock/fault harness pending | Not executed | To be named | Unassigned |
| STM-P0-07 | planned | To be retained with client/server compatibility fixtures and traces | Mixed-version RF=3 pending | Not executed | To be named | Unassigned |
| STM-P0-08 | planned | To be retained with multi-mode read histories and consensus traces | RF=3 churn/apply-lag topology pending | Not executed | To be named | Unassigned |

Gate B is ineligible unless every required P0 row is `passing` or has an independently approved `not-applicable` rationale, with reproducible retained artifacts. Implementing a harness, recording the selected direction, or observing an unretained run is not acceptance evidence.

## 14. Disposition

**Gate-A decision complete.** The local monotonic replication-evidence-age model is approved because it makes a truthful bounded claim without cross-node clock assumptions. Do not mark ADR 0014 Accepted, do not clear its release impact, do not treat existing fields as stable, and do not claim actual value age unless a future separately reviewed safe-time model supplies the required assumptions and Gate-B evidence.
