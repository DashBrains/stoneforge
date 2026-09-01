# Assessment of review 011 — applied cross-references

> **Status:** proposed assessment for approval. This document independently evaluates review 011, verifies the two most recent assessments against the current design, and records the applied documentation-ownership corrections. It does not select a mechanism, numerical limit, clock model, or ADR status.

- **Review assessed:** [011 — approval pass and review of assessment 010](011-adr-approval-pass-and-review-of-010.md)
- **Assessments rechecked:** [008 — assessment of review 007, remaining decisions](008-assessment-of-review-007-remaining-decisions.md) and [010 — assessment of review 009, applied clarifications](010-assessment-of-review-009-applied-clarifications.md)
- **Assessment date:** 2026-08-31
- **Scope:** review 011 Part A verification, Part B ownership findings, ADR-status consistency, and a lookback for missed requirements in assessments 008 and 010
- **Method:** independently compare every claim with the authoritative ADR, architecture, API, and test documents; apply only approved mechanism-neutral corrections; preserve unresolved decisions and release blocks

## Executive conclusion

Review 011 is accurate. Its Part A correctly verifies that assessment 010's four requirement findings and related test obligations were applied without selecting a mechanism. Its Part B correctly leaves ADRs 0007–0016 Proposed and identifies three small but valid ownership links missing from otherwise consistent design prose:

1. ADR 0015 needed to point time-based bootstrap-artifact freshness designs to ADR 0014's clock-model rigor.
2. The `Exchange` bounds and admission discussion in the security/transport architecture needed to identify ADR 0016 as its decision owner.
3. The operational admission-control discussion needed the same ADR 0016 ownership link.

All three corrections have been applied. None changes the underlying decision state. ADRs 0001–0006 remain Accepted, and ADRs 0007–0016 remain Proposed. In particular, approval of requirements added to ADRs 0015 and 0016 does not accept either ADR: neither record yet contains the concrete protocol, limit set, admission mechanism, compatibility contract, or verification evidence required by its release gate.

The lookback found no omitted approved requirement or incorrect status in assessments 008 or 010. Review 011's new findings came from a broader fresh read of adjacent documents and are outside the deliberately bounded scope of assessment 010; they do not invalidate its analysis. Assessment 008's approved decisions and remaining-decision ownership also remain correctly represented in the current corpus.

## Disposition summary

| Item | Verdict | Priority | Applied disposition |
| --- | --- | --- | --- |
| Review 011 Part A verification | **Accurate** | P1 | Confirm the round-9 requirements, cross-contract ownership, error-model closure, and test obligations remain present and mechanism-neutral. |
| ADR 0015 to ADR 0014 precedent | **Valid conditional ownership link** | P1 | Require clock-skew, delay, and conservative uncertainty assumptions if bootstrap freshness uses timestamps or validity intervals; select no clock or freshness model. |
| Architecture 09 to ADR 0016 | **Valid ownership-drift correction** | P1 | Link unresolved `Exchange` numerical limits, admission/rejection semantics, and compatibility to ADR 0016; keep scheduler choice open. |
| Architecture 12 to ADR 0016 | **Valid ownership-drift correction** | P1 | Link operational bounds and admission semantics to ADR 0016; keep throttling/rejection mechanics open. |
| Proposed ADR status pass | **Correct** | P0 | No ADR status change: 0001–0006 Accepted, 0007–0016 Proposed. |
| Assessment 008 lookback | **Accurate and still complete for its declared scope** | P1 | No missing approved change or status correction found. |
| Assessment 010 lookback | **Accurate and complete for its declared scope** | P1 | No defect found; review 011's adjacent-document links are valid follow-up findings rather than corrections to 010's dispositions. |

## Verification of review 011 Part A

Review 011's checks against assessment 010 and the current design are independently reproducible:

- [ADR 0015](../adr/0015-bootstrap-discovery-and-authentication.md) contains explicit fail-closed production behavior and prohibits silent TOFU, skipped chain/expected-identity validation, and unbound endpoint acceptance.
- ADR 0015 separately requires bootstrap-artifact freshness and anti-replay rooted in trust available before metadata is accepted; restore-epoch fencing is mandatory but insufficient on its own.
- [ADR 0007](../adr/0007-idempotency-retention-and-garbage-collection.md) and [ADR 0016](../adr/0016-resource-limits-and-admission-contract.md) distinguish temporary admission pressure, permanent request-contract violations, and retained-idempotency-proof pressure, while preserving ADR 0007's ownership of retained proof.
- ADR 0016 and the [API error model](../api/error-model.md) point to one another for the unresolved permanent-limit error decision. `RETRY_LATER` remains reserved for temporary pressure, and no new stable reason token has been introduced.
- The [correctness matrix](../testing/correctness-matrix.md) and [fault-injection plan](../testing/fault-injection-plan.md) contain specific bootstrap replay/fallback, pressure-classification, permanent-error, semantic-safe splitting, and retained-proof preservation obligations.

Review 011 correctly characterizes these as approved requirements and verification obligations, not accepted implementations. No contradiction was found between its Part A table and the authoritative files.

## Review of the two latest assessments

### Assessment 008

Assessment 008 remains accurate about both accepted and Proposed work:

- ADRs 0001, 0003, 0005, and 0006 were valid durable directions to accept; together with previously Accepted ADRs 0002 and 0004, the index correctly shows ADRs 0001–0006 as Accepted.
- ADRs 0007 and 0008 still require concrete accepted and verified mechanisms before their release blocks can lift.
- The joint idempotency-replay-after-revocation question remains explicitly open across ADRs 0007 and 0008.
- ADR 0009/0012 sequencing, ADR 0010 concurrent-backup coordination, ADR 0013 read-readiness evidence, and ADR 0014 `STALE` age scope remain correctly assigned.
- ADRs 0015 and 0016 remain valid release-blocking commissioning records rather than selected protocols.

No missing applied approval, stale ADR status, or contradictory owner was found. Its staged queue remains a sound dependency order.

### Assessment 010

Assessment 010 remains accurate within its explicit scope of review 009's four findings:

- all four gaps were valid;
- their requirements and verification obligations were applied;
- no trust anchor, signed-manifest format, anti-replay algorithm, resource cap, pressure action, error token, or request-splitting policy was selected; and
- no ADR status changed.

Review 011's ADR 0014/0015 and architecture-to-ADR-0016 references are genuine improvements, but they concern ownership discoverability in adjacent documents. Assessment 010 was scoped to applying and validating review 009's four findings, not to re-auditing every parallel architecture paragraph. The new links therefore improve corpus navigation and prevent future drift without establishing that assessment 010 missed or misapplied an approved requirement.

## Applied ADR 0015 / ADR 0014 relationship

**Verdict: valid conditional precedent, P1.**

A monotonic artifact version or generation can establish ordering without making a cross-node wall-clock freshness claim. A timestamp or validity interval instead depends on a defined clock, skew bound, delay treatment, and conservative behavior under uncertainty. That is the same class of rigor ADR 0014 requires before `max_age_ms` can claim time-based freshness.

ADR 0015 now points to ADR 0014 for that rigor only if the eventual bootstrap mechanism selects a time-based model. This cross-reference does not:

- make bootstrap freshness depend on bounded-staleness reads;
- require timestamps or validity intervals;
- select local evidence age, actual value age, safe time, or another clock model;
- define an artifact format or anti-replay store; or
- change either ADR's Proposed status.

The owner boundary remains clear: ADR 0015 owns bootstrap-authority currentness and anti-replay, while ADR 0014 supplies precedent for the assumptions required by any time-based freshness claim.

## Applied ADR 0016 architecture ownership

**Verdict: valid ownership-drift correction, P1.**

The internal Raft API already assigns enforceable encoded envelope and batch limits to ADR 0016. The parallel architecture prose described bounded envelopes, queues, fairness, and admission behavior without naming the same owner. That omission could allow future edits to invent limits or error behavior outside the ADR that owns their amplification, compatibility, and rejection contract.

The security/transport and operations/SLO documents now link their unresolved numerical bounds and admission/rejection semantics to ADR 0016. They continue to state operational invariants—bounded queues, fair progress, and pre-exhaustion pressure handling—without selecting:

- queue sizes or message caps;
- interleaving, reserved streams, or another scheduler;
- throttle versus reject behavior;
- quotas or reservations;
- retry timing;
- compatibility classification; or
- a permanent API error reason.

This is a documentation ownership repair, not a resource-policy decision.

## ADR status verification

The current index remains correct:

- **Accepted:** ADRs 0001–0006.
- **Proposed:** ADRs 0007–0016.

Review 011 explicitly concludes that none of the ten Proposed ADRs is ready for acceptance. Its approvals cover previously applied requirements and tests, not the concrete mechanisms those records commission. Consequently, no ADR file or `docs/adr/README.md` status row changes in this pass.

The ADR README must be updated whenever an ADR is actually accepted, superseded, or otherwise changes status. No such update is appropriate here because doing so would contradict review 011's explicit status conclusion.

## Remaining decision queue

### Authority and externally visible safety

1. Select and verify ADR 0015's bootstrap trust anchor, authority representation, enrollment protocol, freshness/anti-replay mechanism, rotation, exception policy, and recovery authority.
2. Select ADR 0008's authorization mechanism jointly with ADR 0007's replay-after-revocation behavior.
3. Select ADR 0007's retention horizon, GC, post-expiry, snapshot/recovery, split handoff, and retained-pressure mechanism.
4. Select ADR 0016's numerical limits, admission layers, amplification accounting, compatibility class, and permanent-error contract.
5. Select ADR 0014's age model and `STALE` scope before stabilizing time-based fields or reusing its assumptions in a time-based bootstrap design.

### Transition, recovery, and product scope

6. Resolve ADR 0012's publication/fencing mapping and ADR 0009's allocator as a sequenced or joint decision.
7. Select ADR 0010's sealed-snapshot and concurrent-backup coordination protocol before changing the current barrier.
8. Obtain product approval for ADR 0011 topology profiles and truthful tolerance claims.
9. Select ADR 0013's Raft-log backend and I/O-isolation mechanism from benchmark evidence.
10. Select the `Exchange` scheduler consistently with ADR 0016's accepted bounds and resource-accounting evidence.

## Approval boundary

Approval of this assessment should authorize the three applied cross-references and the recorded verification of reviews 008–011. It should **not** by itself:

- change any ADR status or imply that an approved requirement is an accepted mechanism;
- select a bootstrap trust anchor, signing format, manifest representation, enrollment service, or recovery authority;
- select monotonic versioning, timestamps, validity intervals, a time source, skew bound, delay model, or anti-replay storage;
- define `max_age_ms` or `observed_age_ms` semantics;
- select any key, value, batch, scan, Raft-entry, envelope, queue, or snapshot numerical limit;
- select a queue scheduler, control stream, admission algorithm, throttle, quota, reservation, rejection, retry, or cleanup mechanism;
- add or freeze an API error token, protobuf field, or gRPC mapping;
- select idempotency retention, GC, post-expiry, pressure, or authorization-revocation behavior;
- lift a release block before a concrete mechanism is accepted and verified; or
- claim implementation or automated test coverage.

ADRs 0001–0006 remain Accepted. ADRs 0007–0016 remain Proposed.
