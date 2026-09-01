# Assessment of review 009 — applied clarifications

> **Status:** proposed assessment for approval. This document evaluates review 009's four new requirement findings and verifies their application; it does not select any remaining protocol, mechanism, limit, or error contract.

- **Review assessed:** [009 — approval pass and review of assessment 008](009-adr-approval-pass-and-review-of-008.md)
- **Assessment date:** 2026-08-31
- **Scope:** review 009 Part B findings for ADR 0015 and ADR 0016, including their interface with ADR 0007 and the API error model
- **Method:** independently verify the gap, identify its authoritative owner, add only mechanism-neutral requirements and tests, and retain the existing ADR and release-status boundaries

## Executive conclusion

Review 009's Part A is accurate. ADRs 0001, 0003, 0005, and 0006 remain Accepted durable directions. ADRs 0007–0016 remain Proposed because none contains the concrete mechanism or product choice needed to satisfy its release gate.

All four new Part B observations are valid:

1. ADR 0015 needed an explicit prohibition against silent insecure bootstrap fallback.
2. ADR 0015 needed bootstrap-artifact freshness and anti-replay independent of restore epochs.
3. ADR 0016 and ADR 0007 needed a shared ownership boundary for per-command versus accumulated idempotency pressure.
4. ADR 0016 needed to name and close the exact permanent-limit error question already present in the API error model.

These findings have been applied as requirements and verification obligations. No trust-anchor mechanism, signed-manifest format, freshness algorithm, resource cap, pressure response, error token, or request-splitting policy has been selected.

## Disposition summary

| Item | Verdict | Priority | Applied disposition |
| --- | --- | --- | --- |
| ADR 0015 insecure defaults | **Valid security invariant** | P0 | Require fail-closed bootstrap; prohibit silent TOFU, skipped validation, and unbound endpoints; any exception must be explicit, scoped, and audited. |
| ADR 0015 artifact replay | **Valid authority-freshness gap** | P0 | Require pre-metadata freshness/anti-replay independent of restore epoch and test replay after ordinary replacement or trust changes. |
| ADR 0016 / ADR 0007 pressure ownership | **Valid cross-contract gap** | P0 | Distinguish temporary pressure, permanent command violations, and retained-proof pressure; preserve ADR 0007 ownership of proof safety. |
| ADR 0016 / API error model | **Valid API-contract gap** | P1 | Require explicit choice between current `INVALID_KEY`/`INVALID_ARGUMENT` treatment and an additive reason; reserve `RETRY_LATER` for temporary pressure. |

## Verification of review 009 Part A

Review 009 correctly confirms the previous round:

- ADR 0001 is Accepted with `read-consistency policy` and merge deferral.
- ADR 0003 accepts adapter isolation and library evaluation gates, not a concrete library.
- ADR 0005 accepts explicit consistency modes and ReadIndex strong reads while leaving ADR 0014 Proposed.
- ADR 0006 accepts range-local atomicity and explicit cross-range rejection.
- ADR 0007 and ADR 0008 require a concrete accepted and verified mechanism before their release blocks lift.
- Idempotency replay after authorization revocation is jointly owned by ADR 0007 and ADR 0008 but remains undecided.
- ADR 0009/0012 sequencing, ADR 0010 backup concurrency, ADR 0013 read-readiness evidence, and ADR 0014 `STALE` scope are present and remain Proposed.
- ADRs 0015 and 0016 are correctly created as commissioning records rather than accepted protocols.

No ADR status change follows from review 009.

## ADR 0015 findings

### Fail-closed bootstrap behavior

**Verdict: valid and release-critical, P0.**

The architecture already requires mTLS, expected service-identity validation, and a bootstrap authority stronger than address reachability, DNS, or a cluster-ID claim. However, those positive requirements did not explicitly prohibit an SDK or enrollment component from weakening them when configuration was missing or first contact failed.

Silent trust on first use is especially dangerous here because the first accepted peer can supply the routing authority the client subsequently uses to validate redirects. Skipping chain/identity validation or accepting an unbound endpoint has the same circular-authority problem.

The applied invariant therefore requires production bootstrap to fail closed. Any reduced-verification exception must be:

- explicitly requested rather than inferred from missing configuration;
- narrowly scoped to a documented non-production/recovery context;
- visible in status and audit evidence; and
- incapable of disabling production mTLS or the accepted cluster-authority proof.

This requirement does not decide whether Stoneforge will expose such an exception at all, what API would enable it, or what evidence would be permitted.

### Bootstrap-artifact freshness and anti-replay

**Verdict: valid distinct protocol requirement, P0.**

A signature proves that an artifact was authorized by a signing identity; it does not prove that the artifact is still current. Restore epochs reject authority from a previous restored world, but ordinary node replacement, endpoint changes, voter changes, or trust rotation can supersede a bootstrap artifact without changing the restore epoch.

A future protocol must therefore define currentness using trust available before metadata is accepted. Candidate roots may include deployment-pinned state, an external identity/enrollment service, durable client/node trust state, or another reviewed authority. This assessment selects none of them.

The accepted protocol must answer:

1. which artifact fields identify a version, generation, validity interval, or supersession relation;
2. which pre-metadata authority vouches for currentness;
3. how clients and joining nodes remember or recover anti-rollback state;
4. behavior for a correctly signed but superseded voter/endpoint set;
5. rotation and rollback without allowing replay; and
6. disaster-recovery reset rules and operator authorization.

Testing now explicitly includes replay after normal replacement and trust changes, separately from stale post-restore artifacts.

## ADR 0007 and ADR 0016 pressure boundary

**Verdict: valid cross-contract ownership gap, P0.**

Three conditions were previously easy to conflate:

1. **Temporary admission pressure:** queues, CPU, memory, disk, or another resource is temporarily busy and the same request may succeed after backoff.
2. **Permanent request-contract violation:** the encoded request exceeds an accepted size/count/shape limit and cannot succeed unchanged.
3. **Retained-idempotency-proof pressure:** accepting new identities or failing to advance GC risks exhausting the durable state needed to resolve retries safely.

ADR 0016 owns per-command limits, encoded-size accounting, amplification, admission layers, and compatibility. ADR 0007 owns the retention horizon, GC, post-expiry outcome, durable proof, and behavior when retained proof approaches capacity. Neither may independently define a pressure result that contradicts the other.

In particular, retained-proof pressure must not be hidden as ordinary temporary overload if that would encourage indefinite retries while safety capacity continues to degrade. It also must not be treated as a permanent malformed request, and capacity enforcement must never delete retained proof outside the accepted idempotency protocol.

The applied cross-references preserve those owners without selecting whether the eventual response is throttling, refusal, session admission, quota reservation, an operational stop, or another mechanism.

## ADR 0016 and the API error model

**Verdict: valid API-contract closure requirement, P1.**

The existing API error model uses `INVALID_KEY` with gRPC `INVALID_ARGUMENT` for key, span, limit, or request-shape violations and `RETRY_LATER` with `UNAVAILABLE` for temporary inability to serve. It already asked whether ADR 0016 should retain the broad permanent reason or add a more precise stable reason.

ADR 0016 now explicitly owns that choice. The eventual accepted contract must define:

- whether permanent encoded-size/count violations remain `INVALID_KEY`/`INVALID_ARGUMENT`;
- whether an additive stable reason provides a concrete client benefit;
- which violations require the caller to shrink or otherwise alter the request;
- whether any operation may be split, and proof that splitting preserves atomicity and semantics;
- how scans use pagination/continuations rather than semantic rewriting; and
- how internal envelope/snapshot violations are represented consistently.

`RETRY_LATER` is reserved for genuinely temporary pressure. A permanently oversized request must not be returned as retryable overload, and an unchanged invalid request does not become valid through backoff. This assessment does not add a reason token or choose the final mapping.

## Applied verification coverage

The correctness and fault-injection plans now require:

- silent TOFU, skipped chain/identity validation, and unbound endpoint attempts;
- explicit audit evidence for any permitted reduced-verification exception;
- replay of formerly valid bootstrap authority after ordinary replacement, endpoint changes, and trust rotation;
- separate oracles for temporary pressure, permanent request invalidity, and retained-proof pressure;
- permanent violations never masquerading as `RETRY_LATER`;
- split guidance only where original semantics and atomicity survive; and
- retained idempotency proof never being silently discarded under capacity pressure.

These are test obligations for the eventual mechanisms, not claims of implemented coverage.

## Remaining decision queue

### Authority and client safety

1. Select ADR 0015's pre-metadata trust anchor, bootstrap authority representation, enrollment protocol, freshness/anti-replay mechanism, rotation, exception policy, and recovery behavior.
2. Select ADR 0008's authorization enforcement/propagation mechanism together with ADR 0007's replay-after-revocation rule.
3. Select ADR 0007's retention, GC, post-expiry, and retained-pressure mechanism jointly with ADR 0016's resource classification.
4. Select ADR 0016's numerical limits, configurability, compatibility class, admission layers, and permanent error contract.
5. Select ADR 0014's bounded-staleness and `STALE` age semantics.

### Transition, recovery, and product scope

6. Resolve ADR 0012's publication mapping and ADR 0009's allocator.
7. Select ADR 0010's seal/release and concurrent-backup protocol before changing the full-duration barrier.
8. Obtain product approval for ADR 0011 topology profiles.
9. Select ADR 0013's Raft-log and I/O-isolation mechanism from benchmark evidence.

## Approval boundary

Approval of this assessment should authorize the mechanism-neutral requirements and tests applied from review 009. It should **not** by itself:

- select TOFU, a signing format, certificate authority, enterprise identity system, enrollment service, bootstrap endpoint format, or pre-metadata trust anchor;
- authorize an insecure or reduced-verification bootstrap mode;
- select a manifest version field, sequence, timestamp, validity interval, anti-replay store, or freshness algorithm;
- select an idempotency horizon, GC watermark, retained-state quota, pressure response, or post-expiry outcome;
- select any key, value, batch, scan, Raft-entry, envelope, snapshot, queue, or retained-table numerical limit;
- select a throttle, queue, quota, reservation, rejection, or cleanup mechanism;
- add or freeze an API error reason, protobuf field, gRPC mapping change, or internal error representation;
- claim that a request can be split safely without an operation-specific proof;
- reinterpret `RETRY_LATER` as valid for permanent request violations;
- change any ADR status; or
- lift any release block before a concrete mechanism is accepted and verified.

ADRs 0001–0006 remain Accepted. ADRs 0007–0016 remain Proposed.
