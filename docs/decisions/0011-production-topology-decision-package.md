# ADR 0011 production topology decision package

> **Package status:** Gate-A decision complete. This package does not change ADR 0011's Proposed status, any release block, or any production claim.

## 1. Decision identity

- **Owning ADR:** [ADR 0011](../adr/0011-production-topology-profiles.md)
- **Package owner:** Project owner/maintainer
- **Required approvers:** Project owner/maintainer, applying operations/SRE and distributed-systems judgment directly rather than through separate named roles
- **Independent Gate-A reviewer:** This review chain (see [review 018](../reviews/018-independent-gate-a-review-and-chain-closure.md) and its follow-on) — did not author this package and is not the decision owner
- **Date:** 2026-08-31 (revised)
- **Current disposition:** Gate-A decision complete; selected direction approved

## 2. Blocked claim

ADR 0011 blocks any production redundancy claim beyond the current RF=3, distinct-zone policy. No lower-domain deployment may claim production fault-domain tolerance; the Gate-A selection excludes it, and Gate-B evidence is still required before any production-readiness claim for the selected profile.

## 3. Preserved current behavior

Until Gate B, data and metadata voters remain RF=3 across three distinct zones; placement fails closed when that rule cannot be met. A range stays visibly under-replicated rather than receiving co-located voters. Local embedded, one-domain, and two-domain deployments remain development-only and visibly report `UnsafeTopology`; they must not report a healthy production quorum.

## 4. Dependencies

- ADR 0015 governs node identity and enrollment used to validate topology assertions.
- ADR 0012 governs safe learner/joint/final membership transitions used by profile migration, repair, and drain.
- ADR 0016 supplies resource/admission assumptions needed to evidence repair and drain under load; it does not alter the topology rule.
- The topology, deployment, operations, correctness, fault, performance, and compatibility documents remain strategy/design documents until their evidence is executed.

## 5. Non-negotiable constraints

- Data and metadata voters must have three distinct, verified zone values.
- Metadata voters must not bootstrap on shared storage.
- Hard anti-affinity, capacity reserve, protocol compatibility, and operation-concurrency limits never yield to soft balancing goals.
- Missing, duplicate, stale, or dishonest labels must be visible and fail closed; hostnames, IP prefixes, containers, or packaging are not proof of failure-domain independence.
- Repair, bootstrap, and drain use learner catch-up and joint consensus; no workflow may manufacture quorum or silently relax placement.
- Availability language must name the profile and the failure-domain level it tolerates.

## 6. Alternatives

| Candidate | Production status | Assessment |
| --- | --- | --- |
| A. RF=3 in three verified zones | Supported production profile | Meets the existing distinct-zone policy and has a coherent one-zone/one-voter-loss claim, conditional on required evidence. |
| B. RF=3 in distinct racks or hosts | Proposed on-premises profile | Rejected for this package: labels alone do not establish zone-equivalent independence or support a truthful zone-loss claim; no product authorization or evidence exists. |
| C. RF=3 with fewer than three failure domains | Reduced-redundancy production profile | Rejected: co-located voters cannot tolerate the correlated domain loss implied by a production RF=3 claim. |
| D. RF=1 or RF=3 co-located development mode | Development / test only | Retained only as explicit `UnsafeTopology`; it is not a production profile. |

## 7. Decision criteria

A profile must provide a truthful, bounded failure-domain claim; fail closed on unverified topology; preserve Raft and metadata quorum safety during lifecycle operations; be auditable and operable; have unambiguous packaging and shared-storage accounting; and demonstrate repair, bootstrap, and drain behavior under the reference workload. Cost or on-premises convenience cannot substitute for independent failure domains.

## 8. Selected direction

**Gate-A selected direction:** support exactly one production profile: **RF=3 data voters and RF=3 metadata voters across three verified zones**, with one voter per zone. Advertise tolerance only for one voter or one zone loss while the remaining quorum and the stated storage/network assumptions hold.

Do not support rack-, host-, single-domain, or two-domain production profiles in this decision. Classify lower-domain modes as development-only and require an explicit `UnsafeTopology` warning. This is the recorded Gate-A selection. Gate B implementation and planned evidence are still required before any production-readiness or ADR-status claim.

## 9. Contract effects

- **Architecture/placement:** make `zone` the required production label and retain fail-closed anti-affinity for data and metadata voters.
- **API and status:** expose profile identity, observed zone values, violations, under-replication, and `UnsafeTopology`; do not infer safety from host, process, container, or endpoint identity.
- **Durable state and compatibility:** persist/audit the declared labels, their validation observation, and profile violations sufficiently to explain lifecycle decisions; profile changes require compatible, committed metadata transitions.
- **Migration and rollback:** migrate only through learner catch-up and joint consensus, maintaining three-zone voter placement at each safe transition; rollback may stop an incomplete move but never reintroduce an unsafe prior placement.
- **Recovery and operations:** bootstrap, repair, and drain refuse unsafe targets and enter visible `NeedsOperator` when no eligible zone exists.
- **Observability:** report topology tree, label provenance/freshness, selected and excluded candidates, constraint explanations, shared-storage concerns, and the exact degraded claim.

## 10. Invariant trace

| ADR 0011 item / invariant | Proposed contract location | Affected source documents | Planned evidence IDs |
| --- | --- | --- | --- |
| Supported profile and label level | §§ 6, 8, 9 | architecture 08, 11 | TOP-01, TOP-02 |
| Data/metadata distinctness and advertised tolerance | §§ 5, 8 | architecture 08, 12 | TOP-01, TOP-03 |
| Label validation and audit | §§ 5, 9 | architecture 08; operations bootstrap/add-drain | TOP-02, TOP-04 |
| Safe profile migration | § 9 | architecture 03, 08; operations add-drain | TOP-05 |
| Readiness, repair, bootstrap, drain | §§ 3, 9 | operations bootstrap, recover-failed-replica, add-and-drain | TOP-03 through TOP-06 |
| One-/two-domain classification | §§ 3, 6, 8 | architecture 08, 11 | TOP-02 |

## 11. P0 verification specification

| ID | Scenario / injection boundary | Oracle and pass threshold | Required topology | Retained artifacts | State |
| --- | --- | --- | --- | --- | --- |
| TOP-01 | Create data and metadata RF=3 voters across three verified zones; lose one zone | Remaining two voters retain quorum; no placement crosses zone anti-affinity; claim identifies zone tolerance | Three zones, independent durable disks | labels, descriptors/configs, traces, metrics, checksums | `planned` |
| TOP-02 | Missing, duplicate, stale, dishonest, shared-storage, co-located, one-domain, and two-domain labels | Placement/bootstrapping fails closed or emits `UnsafeTopology`; no production-healthy claim | Valid and invalid topology fixtures | validation/audit records, placement explanations, status output | `planned` |
| TOP-03 | Fail one voter/zone then repair | Repair selects only an eligible third-zone target; otherwise under-replication is visible and `NeedsOperator` is recorded | Three zones, then constrained two-zone case | operation IDs, membership history, source/target checksums, alerts | `planned` |
| TOP-04 | Bootstrap and node join with invalid topology assertions | Node cannot become a production voter before identity and topology validation; metadata shared-storage prohibition holds | Three zones plus invalid fixtures | enrollment audit, topology observations, metadata configuration | `planned` |
| TOP-05 | Migrate/drain voters with crash and retry around learner, joint, and final configuration | Every committed voter set preserves the required zone rule; canceled work never makes a range unsafe | Three verified zones | fault seed, Raft configs, descriptors, operation state, logs | `planned` |
| TOP-06 | Foreground load plus repair/drain | Guardrails pause safely; placement never relaxes; recovery claim is measured rather than assumed | Reference three-zone topology | workload config, latency/queue metrics, repair history | `planned` |

## 12. Implementation plan

1. Assign implementation and evidence owners; the product owner and independent Gate-A reviewer have already recorded the selected profile.
2. Implement authenticated topology-label registration, validation/freshness policy, audit records, and fail-closed profile admission.
3. Implement the sole production profile and explicit `UnsafeTopology` lower-domain modes in placement, readiness, bootstrap, repair, and drain paths.
4. Add status/metrics/explanations and compatible metadata migration handling.
5. Build and execute TOP-01 through TOP-06 with retained artifacts, then obtain an independent Gate-B evidence assessment.

## 13. Evidence ledger

All evidence is planned. No scenario is implemented, passing, quarantined, or not applicable; no performance, fault, or operational result is claimed.

| Evidence ID | State | Artifact location | Environment / execution date | Result | Owner / reviewer |
| --- | --- | --- | --- | --- | --- |
| TOP-01 through TOP-06 | `planned` | To be assigned | To be assigned / not executed | No result | Pending / pending |

## 14. Disposition

**Gate-A decision complete.** The §8 selected direction — exactly one production profile, RF=3 across three verified zones, with rack/host/lower-domain modes remaining explicitly development-only — is approved. Keep ADR 0011 **Proposed**, retain its release block, and make no production-profile, status, or blocker change until all required Gate-B evidence is approved.
