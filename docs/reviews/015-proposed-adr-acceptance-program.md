# Proposed ADR acceptance program

> **Status:** live decision program, approved for use with the Review 016 independence and evidence-aggregation corrections applied. This document tracks the work required to turn ADRs 0007–0016 from commissioning records into selected and evidenced decisions. It does not itself select a mechanism or change an ADR status.

- **Program date:** 2026-08-31
- **Current baseline:** ADRs 0001–0006 Accepted; ADRs 0007–0016 Proposed
- **Historical basis:** [Assessment 008](008-assessment-of-review-007-remaining-decisions.md), [assessment 010](010-assessment-of-review-009-applied-clarifications.md), [assessment 012](012-assessment-of-review-011-applied-cross-references.md), and [assessment 014](014-assessment-of-review-013-and-adr-closure-program.md)
- **Purpose:** provide one current dependency order, decision-package template, evidence ledger, and status gate for every remaining ADR
- **Decision-package portfolio:** [candidate package index](../decisions/README.md)

## Program invariant

**Requirements approval is not mechanism selection. Mechanism selection is not implementation verification. Implementation verification is not ADR acceptance until an independent approval records that conclusion.**

Every remaining ADR has valuable requirements and planned tests, but none is ready to become Accepted. A status change requires a concrete selected direction, aligned contracts, implementation, retained passing evidence, independent assessment, explicit approval, and a synchronized ADR index update.

## Two-gate lifecycle

### Gate A — decision complete

A decision package reaches decision complete only when it:

1. names the accountable decision owner and required approver role;
2. states the exact release claim blocked by the ADR;
3. preserves the current safe behavior while the decision remains Proposed;
4. compares concrete alternatives and records rejected tradeoffs;
5. selects one implementable mechanism or explicit product profile;
6. addresses every numbered decision item and required invariant in the owning ADR;
7. defines API, wire, durable-format, compatibility, migration, recovery, rollback, observability, and operational consequences where applicable;
8. maps affected architecture, API, runbook, error, and test documents; and
9. defines objective P0 verification scenarios, fault schedules, oracles, required topology, retained artifacts, and pass criteria.

A named, substantive design reviewer who did not author the package and is not the sole decision owner must independently approve the selected direction at this gate. Required domain approvers remain accountable for the decision, and the package must record its author, decision owner, independent reviewer, and each approver disposition. The ADR remains **Proposed** because the implementation and its evidence do not yet exist.

### Gate B — acceptance evidence

An ADR becomes eligible for Accepted only when:

1. the Gate-A design is implemented without an unreviewed semantic deviation;
2. every required P0 correctness and fault scenario has been executed;
3. mixed-version, restore, downgrade, rollback, security, operational, and performance evidence exists where required;
4. evidence includes reproducible configuration, versions, topology, seeds, event traces, logs, metrics, committed/applied state, checksums, and failure artifacts;
5. quarantined or flaky tests have an explicit release restriction and expiry rather than being silently retried into success;
6. the authoritative architecture, API, compatibility, operations, and verification documents describe the implemented contract;
7. an independent evidence assessment maps results back to every invariant; and
8. an approval review explicitly authorizes the ADR status change and the release claim it unblocks.

An ADR is Gate-B eligible only when every required P0 scenario across every evidence class listed for that ADR is `passing` or is `not-applicable` with an explicit approved rationale. A missing required scenario, or any required scenario still `planned`, `implemented`, or `quarantined`, prevents Gate-B eligibility even if other scenarios pass.

Only the Gate-B application changes the ADR header and matching row in `docs/adr/README.md` to **Accepted**. If any condition fails, the ADR remains Proposed and the existing release block stays in force.

## Evidence states

| State | Meaning | Satisfies Gate B? |
| --- | --- | --- |
| `planned` | Scenario or benchmark is specified but no harness/evidence exists. | No |
| `implemented` | Harness exists, but the required execution is absent or incomplete. | No |
| `passing` | Required repetitions pass with retained reproducible artifacts. | Yes, for that trace row |
| `quarantined` | Evidence is flaky, failing, or temporarily waived with owner, expiry, and release restriction. | No |
| `not-applicable` | A reviewed rationale proves the selected design does not require this evidence. | Yes, only with approval |

The existing correctness, fault-injection, compatibility, and performance documents are currently strategies. Their rows are `planned` unless a later evidence record demonstrates otherwise.

## Package lifecycle

Decision packages use these auditable workflow states:

1. `Draft` — alternatives and a recommended candidate may exist, but no Gate-A approval has been recorded.
2. `Gate-A decision complete` — the named owner, required domain approvers, and independent reviewer have approved one selected design; the ADR remains Proposed.
3. `Evidence in progress` — implementation or verification work exists, but the aggregate Gate-B rule is not yet satisfied.
4. `Gate-B eligible` — every required P0 scenario in every listed evidence class is `passing` or approved `not-applicable`, and the package is ready for independent evidence assessment and explicit acceptance review.
5. `Accepted ADR` — the independent evidence assessment and approval review authorize the synchronized ADR-header and index transition.

These are package workflow states, not additional ADR statuses. A draft, owner selection, or Gate-A completion never changes an ADR from Proposed or lifts a release block.

## Decision-package template

Each package must contain the following sections:

1. **Decision identity:** ADRs covered, package owner, approvers, date, and current disposition.
2. **Blocked claim:** the exact API, implementation, production, or compatibility claim that remains blocked.
3. **Preserved current behavior:** conservative behavior that stays authoritative until Gate B.
4. **Dependencies:** upstream decisions, coupled ADRs, and assumptions that must be accepted jointly or in order.
5. **Non-negotiable constraints:** every owning-ADR invariant and accepted direction that cannot be contradicted.
6. **Alternatives:** concrete implementable candidates, including relevant “retain current behavior” baselines.
7. **Decision criteria:** safety, security, consistency, operability, compatibility, cost, and measurable performance criteria.
8. **Selected direction:** one unambiguous mechanism or product profile, with rejected alternatives and rationale.
9. **Contract effects:** architecture, API/protobuf, durable state, error model, compatibility, migration, rollback, recovery, operations, and observability.
10. **Invariant trace:** ADR item/invariant → selected design section → affected source document → test/evidence ID.
11. **P0 verification specification:** scenario, injection boundary, oracle, required mode/topology, retained artifacts, and pass threshold.
12. **Implementation plan:** components and state transitions required to produce evidence.
13. **Evidence ledger:** state, artifact location, environment, execution date, result, owner, and reviewer.
14. **Disposition:** `Accept design`, `Defer`, `Redesign`, `Supersede`, or after Gate B, `Accept ADR`.

A package containing only alternatives or requirements is not decision complete. A package with a selected design but no passing evidence cannot authorize ADR acceptance.

## Program tracker

| ADR | Current status | Bundle | Release claim blocked | Concrete next deliverable | Gate-B evidence class |
| --- | --- | --- | --- | --- | --- |
| [0015](../adr/0015-bootstrap-discovery-and-authentication.md) | Proposed | A1 — bootstrap authority | Exposed clients and distributed node admission | Select trust anchor, authority artifact, enrollment, anti-replay/currentness, rotation, and recovery protocol | Security, fault, compatibility, recovery rehearsal |
| [0008](../adr/0008-authorization-resource-boundaries.md) | Proposed | A2 — authorization/replay | Public API stabilization and exposed-server authorization claims | Select policy/credential enforcement and propagation plus joint replay-after-revocation rule | Security, split/move, revocation, mixed packaging |
| [0007](../adr/0007-idempotency-retention-and-garbage-collection.md) | Proposed | A2/A3 — replay and retention | Distributed mutations and bounded retry safety | Select identity/fingerprint, horizon, post-expiry, GC, pressure, snapshot/recovery, and split handoff | Correctness, crash, split, snapshot, compatibility |
| [0016](../adr/0016-resource-limits-and-admission-contract.md) | Proposed | A3 — limits/admission | Distributed writes and stable size/rejection contracts | Select measured limits, accounting, admission layers, scheduler relationship, errors, and compatibility | Boundary, amplification, fairness, mixed-version, performance |
| [0014](../adr/0014-bounded-staleness-time-model.md) | Proposed | A4 — read time model | Stable `max_age_ms` and `observed_age_ms` semantics | Select evidence-age or value-age model and define `STALE` scope | Partition, lag, restart, clock where applicable, API conformance |
| [0012](../adr/0012-reconfiguration-publication-and-fencing.md) | Proposed | B1 — transition publication | Automated membership/reconfiguration semantics | Select joint/final publication mapping, configuration identity, client-generation meaning, and fences | Deterministic transition faults and reconciliation |
| [0009](../adr/0009-routing-epoch-allocation.md) | Proposed | B1 — epoch allocation | Complete metadata-directory implementation | Select allocator after/jointly with ADR 0012 event mapping | Concurrency, unknown response, recovery, churn performance |
| [0010](../adr/0010-backup-coordination-and-sealed-snapshots.md) | Proposed | B2 — sealed backup | Safe early barrier release and explicit backup concurrency | Select cut/seal/pin/release/manifest protocol and concurrency model | Split-after-release, crash/resume, corruption, restore, performance |
| [0011](../adr/0011-production-topology-profiles.md) | Proposed | C1 — product topology | Production claims beyond current three-zone RF=3 policy | Product-owner-approved profile matrix, labels, validation, migration, and truthful claims | Placement, failure domains, repair, bootstrap/drain, sign-off |
| [0013](../adr/0013-raft-log-backend-and-io-isolation.md) | Proposed | C2 — log and I/O | Production storage-format freeze | Select backend/isolation from controlled benchmark and recovery evidence | Durability, corruption, migration, hot/cold interference, read readiness |

## Dependency graph

```text
0015 bootstrap authority
  └─ conditional: time-based artifact freshness requires 0014-grade assumptions

0008 authorization ── joint replay-after-revocation rule ── 0007 idempotency
                                                        └─ 0007 retained-proof pressure ── 0016 limits/admission

0012 reconfiguration publication ── before or jointly with ── 0009 epoch allocation

0016 accepted resource/scheduler assumptions ── input to ── 0013 log/I/O evidence

0010 backup and 0011 topology are independent packages, but consume accepted lifecycle and product assumptions.
```

## Wave A — authority and externally visible safety

### A1 — ADR 0015 bootstrap authority

**Decision owner:** security/distributed-systems design owner.

**Required approvers:** security owner and product/operations authority for disaster recovery.

The package must select:

- the pre-metadata trust anchor and how deployments distribute it;
- the bootstrap authority artifact or equivalent proof and its integrity representation;
- client validation of endpoints, redirects, cluster identity, metadata authority, and restore epoch;
- mutual node authentication and binding among certificate/service identity, cluster ID, node ID, directory, assignment, and restore epoch;
- first-cluster formation and ordinary join/replacement authorization;
- freshness and anti-replay after ordinary endpoint, membership, or trust changes;
- rotation, bounded overlap, cutover, rollback, revocation, and compromise response;
- metadata-quorum recovery evidence and operator authorization threshold;
- whether any reduced-verification mode exists, limited to explicit audited non-production/recovery use; and
- compatibility and migration of trust state and artifacts.

**Candidate comparison must include:** deployment-pinned signed authority, enterprise enrollment/identity authority, and another concrete reviewed option if proposed. A signed object alone is insufficient unless its currentness and rollback prevention are defined.

**Clock dependency:** prefer a monotonic generation/version if it satisfies recovery and client-state requirements. If timestamps or validity intervals are selected, the package must resolve or explicitly consume ADR 0014's clock source, skew, delay, and conservative uncertainty model.

**Primary affected documents:** architecture 02 and 09; operations bootstrap and metadata-quorum recovery; compatibility plan; correctness and fault-injection plans; API contracts if new identity/proof fields are selected.

### A2 — ADR 0008 with ADR 0007 replay-after-revocation

**Decision owners:** security/API owner with state-machine owner.

**Required approvers:** security and client-contract owners.

The package must select:

- namespace/span policy representation and enforcement points;
- credential claims, token/session identity, external identity integration, and key rotation;
- policy distribution, versioning, caching, invalidation, and revocation propagation;
- peer assignment capability and snapshot/replication authorization;
- administrative scopes and audit representation;
- identity bound to retained idempotency results; and
- one deterministic rule for resolving a committed result after permission revocation, including information disclosure and audit behavior.

The rule must preserve the invariant that retry never creates a new unauthorized effect. It must also state whether denial conceals the original outcome and what controlled audit/recovery path, if any, may resolve it.

**Primary affected documents:** ADRs 0008 and 0007; architecture 01, 02, 04, and 09; client/admin API and error model; correctness, fault, and compatibility plans.

### A3 — ADR 0007 retention/GC with ADR 0016 limits/admission

#### ADR 0007 selection

Select:

- idempotency identity, request fingerprint, and result representation;
- retained horizon and client-visible retry contract;
- deterministic post-expiry outcome;
- replicated GC watermark/protocol and crash-atomic apply/GC/result behavior;
- snapshot, restore, and restart representation;
- split handoff and parent/child cleanup ownership;
- retained-proof pressure response that never silently discards proof;
- durable-format and horizon evolution; and
- the already-selected authorization/revocation interaction from A2.

Candidate classes should include time-based, session/sequence, and replicated-watermark approaches, evaluated for client-clock independence, idle/malicious clients, storage amplification, recovery, split fan-out, observability, and compatibility.

#### ADR 0016 selection

Select:

- exact external namespace/key/value/command/batch/scan/page/response limits;
- exact internal Raft entry, append batch, envelope, control message, and snapshot chunk limits;
- logical versus encoded measurement rules and amplification budgets;
- the enforcement layer for each bound, before proposal or unbounded allocation;
- fixed-format, committed cluster-setting, or local-policy classification;
- queue/admission and `Exchange` scheduling relationship;
- mixed-version effective limits, upgrade, downgrade, restore, and configuration rollout;
- stable permanent-limit error mapping and client correction guidance;
- semantics-safe split guidance; and
- three distinct outcomes for temporary pressure, permanent request invalidity, and retained-proof pressure.

Limits must be derived from measured amplification and the reference deployment, not copied from another system. ADR 0016 must not independently redefine retained-proof safety owned by ADR 0007.

**Primary affected documents:** client and internal-Raft protobufs; error model; architecture 01, 03, 05, 09, and 12; correctness, fault, performance, and compatibility plans.

### A4 — ADR 0014 bounded-staleness time model

Select:

- local monotonic evidence age, actual value/safe-time age, or another rigorous model;
- the exact event and clock represented by `observed_age_ms`;
- whether `STALE` shares that definition, reports it only when provable, or needs separate semantics;
- network and apply-delay treatment;
- behavior under stale/unknown leader commit knowledge and partition;
- `max_index_lag` meaning;
- conjunction of age and index bounds;
- zero/absent bounds;
- rejection and response metadata; and
- API compatibility if field names or meanings change.

A user-visible freshness claim must not exceed what the evidence proves. Linearizable reads remain clock-independent.

**Primary affected documents:** client protobuf, API error model, architecture 01, correctness and fault plans, and the ADR 0015 package if it selects time-based artifact freshness.

## Wave B — transition and recovery

### B1 — ADR 0012 and ADR 0009 joint transition package

ADR 0012 must first or jointly select:

- mapping of learner assignment, catch-up, `ConfigJoint`, descriptor publication, `ConfigFinal`, and removal fencing;
- `raft_configuration_id` meaning and commit identity;
- descriptor contents and serving roles at every phase;
- generation and routing-epoch advancement events;
- exact meaning of a matching client generation;
- removed-replica fence timing; and
- crash, retry, restart, and metadata/range leader reconciliation.

ADR 0009 then selects:

- metadata revision, transaction-local allocator, or another atomic epoch source;
- binding between descriptor updates and epoch allocation;
- multi-descriptor commit semantics;
- unknown response retry behavior;
- non-reuse, overflow, snapshot, recovery, and restore rules;
- client cache comparison; and
- churn observability and performance limits.

The committed Raft configuration remains quorum authority; metadata intent cannot change quorum by itself.

**Primary affected documents:** architecture 02, 03, 04, 06, and 07; relevant client/admin/internal API documents; add/drain and upgrade runbooks; correctness, fault, performance, and compatibility plans.

### B2 — ADR 0010 sealed backup

Select:

- metadata cut transaction;
- immutable per-range seal and snapshot identity;
- pin ownership and protected artifacts;
- exact safe topology-barrier release condition;
- topology changes after release;
- coordinator lease, crash, resume, cancellation, and retry behavior;
- manifest closure and `Complete` transition;
- bounded abandoned-upload cleanup;
- key/credential rotation during pin lifetime;
- restore proof; and
- one concurrency rule: serialization, queueing, or proven independent concurrent cuts.

The current full-duration barrier remains authoritative until Gate B proves the selected earlier-release protocol. The decisive fault case is a split after barrier release but before upload completion: restore must reconstruct the original cut.

**Primary affected documents:** backup/restore operations; storage, lifecycle, control-plane, and operations architecture; admin API if selected; correctness, fault, performance, and compatibility plans.

## Wave C — product envelope and storage platform

### C1 — ADR 0011 production topology profiles

**Decision owner:** product owner with operations/SRE and distributed-systems input.

**Required approval:** explicit product authorization.

Select:

- every supported production profile and label level;
- voter distinctness for metadata and data ranges;
- exact failure-domain tolerance advertised by each profile;
- classification of one-/two-domain deployments;
- label validation, audit, and dishonest/stale-label handling;
- migration between profiles; and
- bootstrap, repair, readiness, drain, and `NeedsOperator` behavior.

Retaining only three distinct zones for V1 is a valid selection if no additional profile can support truthful claims. No scheduler may silently relax hard anti-affinity.

**Primary affected documents:** topology/placement, deployment, operations/SLO architecture; bootstrap and add/drain runbooks; placement, repair, fault, and performance evidence.

### C2 — ADR 0013 Raft log and I/O isolation

Select:

- RocksDB-backed Raft log, dedicated append-only engine, or another reviewed backend;
- durable append/hard-state ordering, fsync, truncation, snapshot, and restart behavior;
- engine and physical-device isolation requirements;
- bounded queues, admission, and fairness compatible with accepted ADR 0016;
- corruption and recovery isolation;
- storage-format migration and rollback; and
- observability and operational complexity.

The choice must come from controlled comparative evidence under hot/cold range compaction, WAL, fsync, repair, and transport pressure. Required measurements include append acknowledgement tails, heartbeat/vote delay, election and current-term commit, linearizable-read readiness, replication lag, foreground latency, write stalls, device queues, and recovery behavior.

**Primary affected documents:** ADR 0004 reconciliation, consensus and storage architecture, operations/recovery/upgrade guidance, performance methodology, correctness, fault, and compatibility plans.

## Cross-document trace requirements

Every package must map each decision item and invariant to the authoritative document it changes. At minimum, reviewers must check:

- ADR header, decision, consequences, release impact, and status;
- architecture ownership and Proposed/Open wording;
- client/admin/internal protobuf comments and fields;
- stable error reasons and gRPC mapping;
- durable state, snapshot, backup, and compatibility formats;
- bootstrap, repair, backup, upgrade, and recovery runbooks;
- correctness and fault oracles;
- performance methodology and retained benchmark artifacts; and
- top-level release blockers and ADR index text.

A final acceptance application updates the ADR and README index together. If the release blocker is cleared, it also updates `docs/README.md` and any operational readiness gates in the same reviewed change.

## First executable queue

The next decision cycle should create the **A1 ADR 0015 bootstrap authority package**. It must compare concrete candidates and select one direction; it must not repeat ADR 0015's existing requirement list as if that were progress.

Before selection, the package must answer:

1. What trust can a client or node possess before accepting metadata?
2. What artifact or protocol binds endpoints, cluster identity, metadata authority, and restore epoch?
3. How is artifact currentness proved after ordinary membership or trust changes?
4. Where is anti-rollback state stored, and how is it recovered on a fresh client/node?
5. How do first formation, ordinary enrollment, replacement, revocation, and copied-directory defense differ?
6. How does rotation preserve availability while making superseded authority unusable?
7. What evidence and operator threshold can re-establish authority after metadata-quorum loss?
8. Does the design avoid cross-node time claims? If not, which ADR 0014 clock assumptions become dependencies?
9. Which API fields, durable records, runbook steps, and compatibility rules change?
10. Which P0 security/fault scenarios must pass before ADR 0015 can be accepted?

After A1 design approval, the ADR remains Proposed until its implementation and Gate-B evidence pass.

## Status synchronization rule

For every acceptance:

1. change the owning ADR's status in the same reviewed change;
2. update its `docs/adr/README.md` row and decision summary;
3. update top-level release-block language only for the claim actually unblocked;
4. preserve unresolved residual choices as explicitly non-contractual or commission a follow-on ADR;
5. link the final evidence assessment and approval review; and
6. never infer acceptance from the existence of this program or a decision package.

Current status remains: ADRs 0001–0006 Accepted; ADRs 0007–0016 Proposed.
