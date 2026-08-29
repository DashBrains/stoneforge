# Assessment of review 003 — discussed and deep technical findings

> **Status:** proposed assessment for approval. This document evaluates the items that review 003 did not approve; it does not itself change the Stoneforge design.

- **Review assessed:** [003 — assessment review and deep technical review](003-assessment-review-and-deep-technical-review.md)
- **Assessment date:** 2026-08-29
- **Scope:** Part A items marked **To be discussed**, all Part B technical findings, and the smaller technical observations
- **Method:** verify each claim against the current authority, separate correctness requirements from availability/performance choices, correct overbroad recommendations, and preserve an explicit approval boundary

## Executive conclusion

Review 003's deep technical pass is valuable. All six scored findings identify a real specification gap or engineering risk, but their severity and recommended fixes need calibration:

- T1 is a release-blocking linearizable-read precondition and should be adopted before strong reads are implemented.
- T2 is a valid Raft-library and availability requirement, but PreVote and CheckQuorum are complementary rather than interchangeable.
- T3 identifies ambiguous terminology and publication timing, not a demonstrated Raft safety failure; the design must explicitly separate client-visible descriptor assignment from the committed voter configuration.
- T4 identifies a real layering/deadlock hazard, but internal envelopes still require identity, epoch, version, target, and tombstone checks. Only client-style descriptor-staleness fencing is inappropriate as a blanket transport gate.
- T5 is a real tail-latency and fairness concern already partly acknowledged by the storage design. It also exposes an existing decision-status mismatch between ADR 0004 and architecture document 05.
- T6 is a real application-level head-of-line risk in one ordered multiplexed `Exchange` stream. Snapshot payloads, however, use a separate RPC, so review 003 overstates that specific source of in-stream blocking.

The three Part A discussion items also survive with boundaries: retain and benchmark the V1 metadata design while specifying epoch allocation; design a short backup seal/release protocol before adopting it; and decide the product's supported failure-domain profiles explicitly rather than quietly replacing the current three-zone policy.

An independent pass found one additional issue that contradicts a smaller observation in review 003: `BOUNDED_STALENESS.max_age_ms` is not yet well-defined. Local elapsed time can bound age since replication evidence was observed, but cannot by itself prove wall-clock age of a value created on another node. That contract needs its own P1 decision before the mode is exposed.

## Disposition summary

| Item | Verdict | Priority | Recommended disposition |
| --- | --- | --- | --- |
| A5. Metadata range / routing-epoch mechanism | **Valid open mechanism; no redesign evidence yet** | P2 | Keep the V1 design, specify epoch allocation and atomicity, and use the approved churn benchmark/SLO trigger before redesign. |
| A6b. Short backup seal/release redesign | **Direction valid; protocol incomplete** | P1 | Create a focused ADR/design note proving pinning, cleanup, topology interaction, manifest closure, and restore safety before changing the runbook protocol. |
| A8. Configurable failure-domain level | **Valid product-scope question** | P2 | Decide supported production profiles in an ADR; retain fail-closed placement and truthful failure-tolerance claims. |
| T1. Current-term commit before ReadIndex | **Valid and release-blocking** | P0 | Add an explicit leader-readiness precondition and post-election fault tests. |
| T2. Disruptive-election defense | **Valid with terminology correction** | P1 | Require PreVote or a proven equivalent before library selection; evaluate CheckQuorum separately. |
| T3. Joint consensus vs. descriptor generation | **Valid ambiguity, not a proven safety bug** | P2 | Specify the relationship among directory assignment, `raft_configuration_id`, joint/final commits, and generation publication. |
| T4. Internal-envelope fencing domains | **Valid with an overbroad proposed rule** | P1 | Define transport/adapter validation layers; descriptor staleness alone must not deadlock valid Raft catch-up. |
| T5. Shared RocksDB and I/O fairness | **Valid; partly already documented** | P2 | Reconcile ADR 0004 with document 05, benchmark stalls, and select queues/quotas/backend/device isolation based on evidence. |
| T6. Multiplexed-stream fairness | **Valid with snapshot correction** | P1 | Specify bounded envelopes/queues and priority or stream segregation for election/heartbeat traffic; test hot/cold range interference. |
| N1. Meaning of bounded-staleness age | **New valid contract gap** | P1 | Define whether the field bounds local replication-contact age or actual value age, and state the required clock/delay assumptions and admission formula. |
| Minor. Metadata quorum wording | **Valid editorial ambiguity** | P3 | Say the leader is counted among the quorum rather than sounding additive. |

## Part A — Items left for discussion

### A5 — Metadata range and global routing-epoch mechanism

**Verdict: valid open mechanism; measurement before redesign remains correct.**

The current documents commit to one metadata range and a globally ordered `routing_epoch`, but they do not define how an epoch is allocated or atomically associated with a committed directory revision. Assessment 002's statement that the epoch can come from the same committed ordering is plausible, not an accepted mechanism. Review 003 is right to resist writing that assumption as fact.

The scaling concern remains one serialization domain for control-plane mutations. It is not yet evidence that a second independent counter, lock, network round trip, or bottleneck exists. Conversely, the absence of a specified allocator means the design cannot promise that it does not.

**Recommended action after approval:**

1. Retain one V1 metadata range and the accepted global epoch.
2. Add a short routing/metadata decision defining whether the epoch is the metadata revision itself, a value allocated inside the same transaction, or another mechanism.
3. Require atomic publication of descriptors and the epoch they advertise.
4. Define crash/retry behavior and prohibit epoch regression or reuse.
5. Use the now-documented control-plane churn benchmark and an accepted reference-topology SLO as the redesign trigger.

Do not invent a universal operations-per-second ceiling and do not remove the global epoch without measured evidence and a superseding ADR.

### A6b — Backup cut/seal and asynchronous upload

**Verdict: the direction is worthwhile, but review 003 correctly withholds protocol approval.**

The existing runbook holds a topology barrier until every object is uploaded and verified. That is safe and simple but can block splits, moves, repairs, reconfiguration, and restore for a long time. Releasing the barrier after immutable snapshots are sealed would materially improve availability.

The four named phases are not yet a complete correctness protocol. A design must prove that every object referenced by the original cut remains immutable, retained, discoverable, and restorable while later topology changes proceed. It must also handle a coordinator crash, partial sealing, abandoned uploads, retention limits, parent retirement after split, source-replica loss, encryption-key rotation, and cleanup that races restore.

**Recommended action after approval:** create a dedicated backup-coordination ADR or design note covering:

- the metadata transaction that establishes the cut;
- per-range seal acknowledgement and immutable snapshot identity;
- durable object pin ownership and bounded cleanup;
- the exact condition for safely releasing the topology barrier;
- interaction with split, move, repair, drain, restore, and replica deletion;
- manifest completeness and atomic transition to `Complete`;
- restart/resume and cancellation semantics; and
- a restore proof and fault matrix, including a split after release but before upload completion.

Until that decision is accepted, the runbook should continue to describe and measure the current full-duration barrier rather than imply the shorter protocol exists.

### A8 — Supported failure-domain profiles

**Verdict: valid product-scope question, not a safe editorial substitution.**

The current accepted direction is explicit: RF=3 voters occupy distinct zones, racks may add anti-affinity, and a topology unable to satisfy the rule remains under-replicated. `UnsafeTopology` already covers single-node/co-located cases. Supporting a configurable required level such as zone, rack, or host could make Stoneforge usable in legitimate on-premises deployments, but it changes the advertised failure model and bootstrap/placement contract.

**Recommended action after approval:** create a topology-profile ADR that decides:

- which profiles are production-supported rather than merely syntactically configurable;
- the required label level and distinct-value count for data and metadata voters;
- what failure tolerance may be advertised for each profile;
- whether metadata requires the same or a stricter profile;
- behavior for absent, duplicate, stale, or dishonest labels;
- upgrade/migration between profiles; and
- whether one- and two-domain deployments are development-only or accepted reduced-redundancy modes.

Any accepted profile must remain fail-closed: soft capacity goals cannot weaken its declared anti-affinity. Until this is decided, retain the current zone-based production policy.

## Part B — Deep technical findings

### T1 — ReadIndex after leadership change

**Verdict: valid and P0.**

Documents 03 and ADR 0005 require ReadIndex/quorum confirmation but do not state the leader-readiness precondition that connects it to Raft's current-term commitment rule. A newly elected leader must not serve a ReadIndex-based linearizable read until it has committed an entry in its own term, typically a no-op, or until the selected library provides a demonstrably equivalent safe-read mechanism.

The review's phrase that the local `commitIndex` may be “wrong” is imprecise. The problem is that the new leader has not yet established the safe committed prefix needed for a linearizable read under the current term; current-term commitment supplies that proof.

**Recommended action after approval:** update documents 03 and ADR 0005, define reject-versus-defer behavior (`RETRY_LATER` is sufficient), make leader readiness observable, and add a P0 test requesting a linearizable read immediately after election before any current-term entry commits. Also test leadership churn while the no-op is uncommitted.

### T2 — PreVote and CheckQuorum

**Verdict: valid availability/library-selection gap, with a terminology correction.**

An isolated follower can repeatedly increment its term and disrupt a healthy leader when connectivity returns. PreVote directly addresses this by checking likely election support before incrementing term. CheckQuorum is complementary: it helps a leader step down when it cannot contact a quorum and supports some lease/readiness policies. It is not an equivalent substitute for PreVote's rejoining-follower defense.

The proposed “must never cause a step-down” oracle is too absolute because a real higher term, concurrent partition, or actual loss of quorum can legitimately require one. The oracle should prohibit **avoidable** incumbent disruption while the leader remains current and can contact quorum under the enabled defense.

**Recommended action after approval:** add a Raft-library evaluation gate for PreVote or a documented equivalent, evaluate CheckQuorum separately, define their interaction with deterministic ticks and leader readiness, and add partition-heal tests with a minority replica attempting elections before and after rejoin.

### T3 — Joint consensus and descriptor generation

**Verdict: valid ambiguity, P2; no demonstrated client-visible safety failure.**

The docs use “membership” for two related but different concepts:

- the directory's advertised assignment of replicas that may route or serve on behalf of a range; and
- the Raft group's exact committed voter configuration, including the temporary joint configuration.

A client does not calculate quorum and generally does not need every internal joint phase reflected as a new routing generation. Therefore, a one-bump publication after finalization may be reasonable. It is not automatically the right answer: learner assignment, service eligibility, removal fencing, retries, and failure recovery may require intermediate metadata, and ADR 0002 currently says replica membership changes advance generation/epoch without defining when.

**Recommended action after approval:** specify, without overloading one word:

1. the source of truth for committed `ConfigJoint` and `ConfigFinal`;
2. the meaning and publication timing of `raft_configuration_id`;
3. which learner/current-voter/serving assignments appear in a descriptor at each phase;
4. when `descriptor_generation` and `routing_epoch` advance;
5. what a matching client generation proves during an in-progress change; and
6. crash/retry reconciliation between metadata intent and the range's committed configuration.

Adjust the invariant only after selecting this mapping. Do not claim a matching generation proves the exact voter set is unchanged if internal joint consensus may already have changed it.

### T4 — Descriptor fencing on internal Raft envelopes

**Verdict: valid P1 layering ambiguity; the review's “never a gate” wording is too broad.**

Applying the client-routing acceptance rule wholesale to peer Raft traffic can deadlock catch-up: a replica with stale directory metadata may need valid AppendEntries or snapshot-related consensus progress to learn and converge. Descriptor generation and routing epoch therefore must not, by themselves, cause transport to discard otherwise valid protocol traffic for a known local replica.

Internal traffic still requires strict gates. The transport must authenticate the peer and validate cluster identity, restore epoch, protocol compatibility, addressed node, local range/replica identity, and permanent removal/tombstone fencing. Unknown local replicas may require an explicit bootstrap path rather than blind adapter delivery. Snapshot transfer additionally requires assignment, manifest, and operation-lease checks.

**Recommended action after approval:** define a peer-dispatch contract separating transport identity/version/target validation, consensus-adapter term/log processing, and range-state-machine or snapshot authorization. Mark `descriptor_generation` and `routing_epoch` as diagnostic/routing/reconciliation inputs unless the selected transition protocol defines a specific safe rejection. Add a test proving stale local directory state does not prevent an assigned replica from processing the Raft traffic needed to catch up.

### T5 — Shared RocksDB and I/O fairness

**Verdict: valid P2 engineering risk, but not absent from the design.**

Document 05 already says a RocksDB-backed Raft log couples consensus-log latency and compaction to LSM behavior, so review 003 overstates that the risk is treated only as capacity. The deeper fairness point remains valid. In one RocksDB DB, column families share the WAL, and write stalls can affect the DB broadly. Compaction, fsync queueing, or a hot range can inflate consensus latency for unrelated ranges.

There is also a decision-status inconsistency: accepted ADR 0004 says the single RocksDB database contains `raft_log`, while document 05 calls the Raft-log backend open and permits a dedicated append-only log. That needs reconciliation by a superseding/refining ADR rather than silent prose drift.

**Recommended action after approval:** benchmark cross-range stall propagation and Raft-ack tail latency, then decide among bounded per-range queues, write admission/quotas, RocksDB priority/tuning, a separate Raft-log engine, and possibly device isolation. Include I/O fairness, fsync/truncation semantics, operational complexity, and recovery coordination as decision criteria. Do not mandate one physical device per class before evidence establishes that requirement.

### T6 — Fairness inside the multiplexed Raft stream

**Verdict: valid P1 transport/liveness concern with one factual correction.**

One ordered gRPC `Exchange` stream per node pair can create application-level head-of-line blocking: an envelope or queued burst for a hot range can delay a heartbeat, vote, or small append for a cold range. HTTP/2 flow control does not create independent ordering within one application stream.

Snapshot chunks use the separate bidirectional `TransferSnapshot` RPC, not `Exchange`, and are independently rate-limited in the prose. They may still contend for connection, network, CPU, or storage resources, but they are not necessarily queued ahead of heartbeats inside the same `Exchange` message sequence. Review 003 should not use snapshot payloads as its primary in-stream example.

**Recommended action after approval:** specify maximum envelope and append-batch size, bounded global and per-range queues, fair scheduling, and a control-message fast path. The implementation may use priority interleaving, a reserved control stream, or another measured mechanism, but must prevent one range from monopolizing peer progress. Test a hot range saturating replication while a cold range on the same node pair maintains bounded heartbeat/election latency, including shared connection-window and CPU pressure.

## Additional independent finding

### N1 — `BOUNDED_STALENESS.max_age_ms` has no defined time source

**Verdict: valid P1 client-contract gap.**

Review 003's smaller observation says the age bound can be self-referential and needs no cross-node clock assumptions. That is only true if the contract means “time since this replica locally observed sufficiently recent leader/commit evidence.” Such a measurement does not prove the wall-clock age of the returned value or the time since the corresponding mutation occurred on another node.

The current API and documents use `max_age_ms` and `observed_age` without defining:

- which event starts the timer;
- which node timestamps it;
- whether network delay is included;
- whether clock skew is bounded;
- how an unknown or stale leader commit index affects `max_index_lag`; or
- the exact admission formula when both bounds are supplied.

**Recommended action after approval:** either rename/narrow the guarantee to a locally measured replication-contact/evidence age, or define a safe-time/clock-skew/delay model that supports actual value-age semantics. Specify response meaning, partition behavior, and tests before exposing this mode as a stable freshness contract. `LINEARIZABLE` reads should remain clock-independent through ReadIndex rather than inheriting this model.

## Smaller observations

### Correct design choices

Review 003 is right to credit the prohibition on custom RocksDB comparators, the rule against comparing Raft indexes across ranges, and operation-lease fencing on snapshot chunks. These are supported by the current documents and require no corrective edit.

### Snapshot operation-lease fencing

Carrying `operation_lease_epoch` on snapshot messages is a strong primitive, but the praise in review 003 should not be read as a complete fencing protocol. The future design must specify monotonic durable grant, renewal, revocation, and reassignment; receiver validation on every message; and a final validation at irreversible snapshot activation, learner promotion, or operation finalization. This is a P1 completeness requirement for the T4/repair protocol work, with a test proving that a stale worker cannot activate or finalize after lease ownership changes.

### Metadata quorum acknowledgement wording

The sentence in document 06 saying “the leader and a quorum of voters” can sound as if the leader is additional to the quorum. Standard Raft counts the leader's durable copy among the majority. Rewording it to “the leader, counted among a quorum of voters” is a worthwhile P3 clarification after approval.

## Proposed staged change set after approval

### Stage A — correctness and contract blockers

1. Add T1's current-term-commit precondition and post-election linearizable-read tests.
2. Resolve N1's bounded-staleness age semantics before freezing that mode.
3. Write and review the A6b backup seal/release ADR; retain the current barrier until accepted.

### Stage B — consensus and transport readiness

4. Add T2's PreVote/equivalent library gate and partition-heal tests.
5. Define T4's peer-dispatch and fencing layers.
6. Define T6's bounded queues, message caps, and control-traffic fairness requirement.
7. Resolve T3's descriptor-generation/`raft_configuration_id` mapping across joint consensus.

### Stage C — scope, scale, and storage engineering

8. Specify the A5 routing-epoch allocation mechanism and evaluate it with control-plane churn results.
9. Decide A8 supported failure-domain profiles.
10. Reconcile ADR 0004 and document 05, then benchmark and decide T5's storage/I/O isolation strategy.
11. Apply the metadata-quorum wording clarification.

## Approval boundary

Approval of this assessment should authorize the staged design-document work above. It should **not** by itself:

- select the routing-epoch allocation algorithm;
- accept the backup seal/release protocol before its ADR is reviewed;
- replace the current three-zone production policy with configurable profiles;
- decide the exact descriptor-generation bump timing across joint consensus;
- choose a Raft library, transport scheduler, RocksDB/Raft-log backend, or physical-device layout;
- define the exact bounded-staleness time model; or
- freeze any new wire field or error token.

Each of those decisions must be presented explicitly in its authoritative document or ADR, with consequences and tests, before it becomes an accepted Stoneforge contract. No Part B or discussion-item change has been applied to the design while preparing this assessment.
