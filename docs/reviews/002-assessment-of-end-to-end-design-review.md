# Assessment of review 001 — end-to-end design review

> **Status:** proposed assessment for approval. This document evaluates the review; it does not change the Stoneforge design.

- **Review assessed:** [001 — end-to-end design review](001-end-to-end-design-review.md)
- **Assessment date:** 2026-08-29
- **Scope:** current documentation under `docs/`
- **Method:** verify each claim against the current authoritative document, distinguish correctness gaps from editorial drift, and judge whether the proposed action is proportionate.

## Executive conclusion

Review 001 is useful and should be retained, but it is not fully correct. Its strongest contribution is identifying that the idempotency guarantee is more precise than the retention and garbage-collection design supporting it. It also correctly identifies lifecycle-state ambiguity, authorization-boundary ambiguity, and several documentation-authority issues.

The review overstates or mischaracterizes parts of Findings 2, 5, 6, 7, and 8. In particular:

- there are four relevant lifecycle axes, not three;
- a global routing epoch is not an additional serialization mechanism beyond the single metadata Raft log;
- the backup document currently implies a long-lived barrier, not a brief cut whose duration is merely unclear;
- ranges are exposed as routing identifiers, even though they should probably not be durable client authorization resources; and
- unsupported-topology warnings already exist, although the production support boundary remains insufficiently consolidated.

No finding is wholly without value. The correct response is to accept some findings, accept others with corrected reasoning, and turn the metadata-scaling concern into a measurement requirement rather than redesigning the control plane preemptively.

## Disposition summary

| Finding | Verdict | Priority | Disposition |
| --- | --- | --- | --- |
| 1. Documentation ownership table | **Valid, narrowly scoped** | P1 | Update the concept-authority table; do not require one row per file mechanically. |
| 2. Lifecycle state models | **Valid with corrections** | P1 | Define four independent state axes and their compatibility rules. |
| 3. Admin API prose versus proto | **Valid** | P2 | Make the proto the method-list authority and remove duplicated enumeration. |
| 4. Idempotency retention and GC | **Valid and release-blocking** | P0 | Add a dedicated V1 idempotency decision before distributed writes are implemented. |
| 5. Metadata/global-epoch scaling | **Partially valid** | P2 | Add performance coverage and measured revisit criteria; do not redesign yet. |
| 6a. Reads during split fence | **Valid** | P1 | Specify read/scan behavior and add transition-race tests. |
| 6b. Backup barrier duration | **Concern valid; diagnosis incorrect** | P1 | Split the barrier into a short cut/seal phase and an asynchronous upload phase. |
| 7. Namespace versus range authorization | **Valid with corrections** | P1 | Make namespace/span policy durable; use ranges only as enforcement/routing units. |
| 8. Three-zone topology scope | **Partially valid** | P2 | State supported production failure-domain profiles explicitly. |
| Minor status wording | **Worth a small clarification** | P3 | Cross-link documentation status and ADR decision status. |
| Minor read-default wording | **Valid** | P2 | Say “recommended SDK default,” never server default. |
| Minor admission-control error | **Partially valid** | P3 | Document that overload uses `RETRY_LATER`; a new reason is optional. |

## Detailed assessment

### Finding 1 — Documentation ownership table

**Verdict: valid, narrowly scoped.**

The [documentation index](../README.md) lists all architecture documents in its reading order, so the review is too strong if interpreted as requiring the ownership table to contain one row per file. The table is concept-oriented, not an inventory.

The substantive issue is real: it assigns “Placement and repair automation” to the [control-plane document](../architecture/06-control-plane.md), while the normative placement rules are in [topology and placement](../architecture/08-topology-and-placement.md) and repair behavior is in [replication and repair](../architecture/07-replication-and-repair.md). It also lacks clear authority entries for range splits, security/transport, and failure responses.

**Recommended later change:** replace the combined placement/repair row and add explicit concept rows for:

- range lifecycle and splitting → `04`;
- replica repair → `07`;
- topology and placement → `08`;
- security and transport → `09`;
- failure responses → `10`.

This is worth doing because the corpus explicitly asks contributors to link to one authority rather than restating contracts.

### Finding 2 — Lifecycle state models

**Verdict: valid with factual corrections.**

The review identifies a real implementation hazard but describes only three axes. The corpus actually has four:

1. **Replica membership/consensus state** in [Raft replication and membership](../architecture/03-raft-replication-and-membership.md): learner, voter, leader, recovering, removed.
2. **Replica health/maintenance state** in [replication and repair](../architecture/07-replication-and-repair.md): healthy, degraded, catching up, draining, failed, tombstoned.
3. **Node lifecycle state** in [topology and placement](../architecture/08-topology-and-placement.md): joining, active, draining, maintenance, unavailable, tombstoned.
4. **Range lifecycle state** in [range lifecycle and splits](../architecture/04-range-lifecycle-and-splits.md): serving, split preparing, split fenced, retiring, tombstoned.

The review also overstates vocabulary reuse: `03` uses `Removed`, not `Tombstoned`, and `Leader` is an elected role layered on voter membership rather than a separate configuration class.

The underlying concern remains valid. Code and APIs could otherwise conflate node drain, replica removal, range retirement, and health degradation.

**Recommended later change:** add one authoritative state-model section, preferably in `06` or `07`, with qualified fields:

- `node_state`;
- `replica_membership_state`;
- `replica_health_state`;
- `range_lifecycle_state`.

The section should state independence, derivation rules, transition ownership, and high-risk combinations. Examples include an active node hosting a failed replica, a draining node hosting current voters, and a split-fenced range whose replicas remain healthy voters.

### Finding 3 — Control-plane API prose drift

**Verdict: valid.**

The method list in [control plane](../architecture/06-control-plane.md) omits methods present in [the admin proto](../api/admin-v1.proto), including `GetNode`, `GetRange`, `SplitRange`, and `ChangeReplicas`. The latter two are important protocol entry points, not incidental diagnostics.

The best fix is not to maintain two synchronized lists manually.

**Recommended later change:** make `admin-v1.proto` the method-list authority. The control-plane prose should describe responsibilities and link to the proto rather than enumerate every RPC. It may name a few examples if clearly labelled non-exhaustive.

### Finding 4 — Idempotency retention and deduplication GC

**Verdict: valid and P0.**

This is the review's strongest finding.

The [key model](../architecture/01-key-model-and-consistency.md) states that replaying one idempotency identity does not produce another logical mutation. [Range splitting](../architecture/04-range-lifecycle-and-splits.md) makes retry safety across the split boundary mandatory. [Storage and recovery](../architecture/05-storage-and-recovery.md) makes the deduplication record part of the atomic apply batch.

However, the corpus does not define:

- the deduplication horizon;
- whether it is time-, sequence-, revision-, or session-based;
- the stable response after a record expires;
- crash-safe replicated garbage collection;
- pressure behavior when GC cannot keep up;
- snapshot/log representation of retained records; or
- precise split handoff and child ownership of retained identities.

The review correctly observes that retaining records forever is unbounded, while deleting them without a protocol weakens the stated retry invariant. One wording correction is needed: retention is explicitly open, but dedup-table growth and GC are mostly absent rather than explicitly marked open.

**Recommended later change:** create a dedicated ADR before implementing distributed mutations. It should define:

1. an explicit at-most-once/idempotency horizon;
2. an `IDEMPOTENCY_STATE_EXPIRED` or equivalent stable outcome when the server can no longer prove the original result;
3. client behavior for that outcome—never silently submit the operation as new;
4. a replicated GC watermark/protocol that is atomic with state-machine progress;
5. split transfer/handoff rules;
6. snapshot and recovery rules; and
7. P0 tests around expiry, GC, restart, snapshot installation, leadership change, and split cutover.

Until that ADR is accepted, the retry invariant should be qualified as applying within the retained idempotency horizon, and production-readiness documentation should list the decision as a blocker.

### Finding 5 — Single metadata range and global routing epoch

**Verdict: partially valid; measurement is warranted, redesign is not.**

One metadata Raft range is deliberately conservative for V1. Descriptor publications and durable operation records are serialized through its consensus log. The global routing epoch can be assigned from that same committed ordering; it is not necessarily a second serialization point or an additional network round trip.

Review 001 contains two inaccuracies:

- the statement about removing/revisiting the global epoch appears in [routing and control plane](../architecture/02-routing-and-control-plane.md), not ADR 0002; and
- the current design does not require every node registration to advance the routing epoch—only changes affecting route or authority.

The scaling risk is still real. High rates of splits, replica moves, drains, and repairs can queue behind one metadata leader. Existing cached routes may keep the data plane available, but under-replication and maintenance completion can be delayed.

**Recommended later change:** retain the V1 architecture and extend [performance methodology](../testing/performance-methodology.md) with control-plane churn tests covering:

- concurrent descriptor publication;
- learner/promotion/removal workflows;
- split finalization;
- node drains and lifecycle updates;
- metadata commit latency and queue depth;
- operation backlog and time under-replicated; and
- client stale-route rate/cache churn.

The revisit trigger should be derived from failure to meet an accepted SLO on the reference topology. An invented universal operations-per-second threshold would create false precision before implementation data exists.

### Finding 6a — Reads during `SPLIT_FENCED`

**Verdict: valid.**

The split protocol explicitly rejects mutations after the fence but does not define point-read or scan behavior before child publication. The omission is not an immediate proof of a safety bug, but it leaves implementers free to choose incompatible availability and retry semantics.

A conservative coherent rule would be:

- before child descriptors are published, the parent may serve reads from state applied through the fence;
- linearizable reads still require valid leader authority and an applied ReadIndex barrier;
- bounded/stale reads must still satisfy their advertised bounds and current membership checks;
- scans may complete only within the fenced parent view and must not silently resume across the child boundary;
- after child publication, the parent returns `RANGE_MOVED` for every read and write.

**Recommended later change:** state the selected rules in `04` and add race tests for all read modes and scans around fence commit and directory publication.

### Finding 6b — Backup barrier lifetime

**Verdict: the concern is valid, but the review's interpretation is incorrect.**

The current [backup runbook](../operations/backup-and-restore.md) says the barrier freezes the descriptor set and is released after every snapshot object has uploaded and verified. Review 001 suggests the prose probably means a brief metadata cut. That inference is contrary to the current sequence.

The actual concern is stronger: the documented design appears to hold a cluster-wide topology-transition barrier for the entire upload. A large or slow backup could delay splits, repairs, or other descriptor changes for a long period.

**Recommended later change:** divide backup into phases:

1. **Cut and seal:** briefly fence conflicting topology transitions, capture the metadata descriptor set, and require each referenced range to durably seal an immutable snapshot and register its `(range_id, generation, applied_index, snapshot_id)`.
2. **Release topology fence:** once all snapshot identities are durably recorded and pinned, allow later splits and moves to proceed.
3. **Upload and verify:** transfer immutable sealed objects asynchronously.
4. **Commit manifest:** mark the backup complete only after every object validates; failed uploads retain or release pins according to a bounded cleanup policy.

A test should permit a split after sealing but before upload completion and prove the original manifest cut remains restorable.

### Finding 7 — Namespace and range authorization

**Verdict: valid with a correction to the rationale.**

The key model treats namespace as the logical isolation boundary, while [security and transport](../architecture/09-security-and-transport.md) says clients receive data-range permissions. Because ranges split, move, and receive new IDs, a durable client grant tied directly to range identity would be operationally unstable.

The review says ranges are purely internal and not exposed to clients. That is not strictly true: range IDs and routing metadata appear in the client protocol. They are visible routing/fencing identifiers. Visibility does not make them good durable authorization resources.

**Recommended later change:** define authorization policy over stable logical resources:

- principal;
- action;
- namespace; and optionally
- key span/prefix within the namespace.

The routed range enforces that policy, but splits and moves do not require client reauthorization. Peer authorization remains range-assignment based because replicas must prove they are members of the addressed range. This distinction should be explicit: **client policy is namespace/span based; peer capability is range-assignment based.**

This should be resolved before freezing the public API or implementing authorization. A dedicated security/tenancy ADR may be appropriate.

### Finding 8 — Supported topology below three zones

**Verdict: partially valid.**

The current docs already say that co-located/single-node deployments are unsafe for production quorum claims and expose `UnsafeTopology`. The review therefore overstates that the limitation is completely unnamed.

The unresolved product question is whether Stoneforge requires three *zones* specifically, or three independent values at a configured failure-domain level. Three zones is a strong cloud baseline, but it would unnecessarily exclude valid on-premises deployments with three independent racks or hosts when zone-loss tolerance is not claimed.

**Recommended later change:** define deployment profiles rather than treating `zone` as universally mandatory:

- a production policy declares a required failure-domain level such as `zone`, `rack`, or `host`;
- RF=3 voters occupy three distinct values at that level;
- the advertised failure tolerance is limited to that declared level;
- metadata voters use the same or a stricter policy;
- one- and two-domain deployments remain under-replicated or explicitly non-production unless a separate reduced-redundancy policy is accepted.

This keeps placement fail-closed while allowing the product scope to cover more than one cloud topology.

## Minor findings

### Documentation status versus ADR decision status

**Verdict: worth clarifying, not contradictory.**

The documentation-wide status describes whether a document is current, proposed, open, or deferred. The ADR status describes whether a decision is proposed or accepted. Add a cross-link and label the latter “ADR decision status.”

### ADR 0005 read default wording

**Verdict: valid editorial issue.**

The architecture correctly rejects an unspecified wire value. ADR 0005 should say that `LINEARIZABLE` is the **recommended SDK default when the SDK exposes that choice**, not a server-side default.

### Admission-control error reason

**Verdict: partially valid.**

The error model already says `RETRY_LATER` covers overload. A new reason token is not required for correctness. Add a sentence stating that admission-control rejection uses `RETRY_LATER` with `retry_after_ms` when available. A future typed subreason may improve diagnostics but should not be added without a concrete client need.

## Corrections to review 001 itself

Review 001 should remain an immutable historical review rather than being silently rewritten, but this assessment records these inaccuracies:

1. Finding 2 omits the range lifecycle axis and overstates shared `Tombstoned` vocabulary.
2. Finding 5 attributes the global-epoch revisit note to the wrong document and overstates when the epoch advances.
3. Finding 6's backup interpretation conflicts with the documented full barrier lifetime.
4. Finding 7 overstates that ranges are hidden from clients.
5. Finding 8 underplays existing unsafe-topology warnings.
6. The verdict says every architecture document carries an explicit not-implemented warning; several early documents rely on the corpus-level disclaimer instead.
7. The claim that generation/epoch terminology appears uniformly across “20+ documents” is not substantiated and is praise inflation rather than evidence.

These corrections do not invalidate the review as a whole. They explain why its recommendations should be applied selectively.

## Proposed change set after approval

If this assessment is approved, the design update should be staged as follows.

### Stage A — Safety and semantic blockers

1. Add an idempotency retention/GC ADR and qualify retry guarantees until it is accepted.
2. Define client authorization over namespace/span policy and peer authorization over range assignment.
3. Specify split-fence read/scan behavior.
4. Redesign backup coordination into cut/seal and asynchronous upload phases.

### Stage B — State and authority clarity

5. Add the four-axis lifecycle model and compatibility rules.
6. Correct the documentation ownership table.
7. Make the admin proto the RPC-list authority.
8. Clarify supported failure-domain deployment profiles.

### Stage C — Validation and editorial work

9. Add metadata-control-plane churn benchmarks and measured revisit criteria.
10. Clarify SDK read defaults, status vocabulary, and overload error mapping.
11. Add correctness/fault tests corresponding to idempotency expiry, split reads, backup concurrency, lifecycle combinations, and mixed topology policies.

## Approval boundary

Approval of this assessment should authorize planning and applying the proposed design-document changes. It should **not** by itself accept the future idempotency or authorization ADR decisions; those ADRs should still present their exact contracts and consequences for review.
