# Post-change design review, and review of assessment 004

> **Status:** review, for approval alongside 001–004. This document does not change the Stoneforge design by itself.

- **Documents covered:** [001](001-end-to-end-design-review.md), [002](002-assessment-of-end-to-end-design-review.md), [003](003-assessment-review-and-deep-technical-review.md), [004](004-assessment-of-review-003.md), the applied diff against `docs/` (17 modified files, ADR 0007, ADR 0008), and `docs/` directly.
- **Date:** 2026-08-29
- **Purpose:** (A) verify that the changes applied after 003's approval table actually landed correctly and re-review the design end to end in its current state; (B) independently verify and give an approval verdict — Approved / Dismissed / To be discussed — for every item in assessment 004, the same way 003 did for 002; (C) give a final, current score.

---

## Part A — Fresh review of the design in its current state

### What was applied, and does it hold up

I diffed the current `docs/` tree against the pre-change state and read every changed hunk plus the two new ADRs. The change set corresponds exactly to the items 003 marked **Approved** (including the split-verdict "problem approved, fix to be discussed" item): the ownership table, the five-axis state model, the admin API/proto sync, the idempotency ADR, the authorization ADR, split-fence read rules, the honest backup-barrier documentation, and the three minor wording fixes. Nothing from 003's **To be discussed** items (A5, A8) or Part B (T1–T6) has been touched — correct, since those hadn't been approved yet. Point-checking each:

| Approved item (003) | Applied where | Verification |
| --- | --- | --- |
| 1. Ownership table | `docs/README.md` | Table now has explicit rows for `04`, `07`, `08`, `09`, `10`; the old "Placement and repair automation → `06`" row is replaced by separate `07`→repair and `08`→placement rows, and `06`'s row is retitled "Metadata authority and durable workflows." **Correctly resolved.** |
| 2 / 2a. Five-axis lifecycle model | `docs/architecture/06-control-plane.md` | New "Five independent state axes" section, with a table naming each axis's authority, transition owner, and the specific distinction that matters (`Leader` as a role vs. a configuration class; health states that "do not rewrite the committed voter set"; etc.), plus explicit high-risk combinations and a fail-closed rule. This is exactly the five axes from 003 (node, replica-membership, replica-health, range-lifecycle, operation), not the four from 002. **Correctly resolved**, and done more thoroughly than the minimum ask — it also states expected *combinations*, which neither 002 nor 003 explicitly asked for but is genuinely useful. |
| 3. Admin API prose vs. proto | `docs/architecture/06-control-plane.md` | Prose no longer hand-enumerates methods; it now says the proto is authoritative and gives non-exhaustive examples. **Correctly resolved**, and structurally better than "just add the missing methods" — it can't drift again the same way. |
| 4. Idempotency retention/GC | ADR 0007 (new) + `01`, `02`, `04`, `05`, `07`, `09`, `10`, `12`, `README.md`, `api/error-model.md`, `testing/*` | ADR 0007 is thorough: it correctly does *not* pick a retention mechanism (time/sequence/watermark), states nine required contract elements, five hard invariants, explicit evaluation criteria, and a P0 test list. Every document that previously stated the retry guarantee unconditionally now qualifies it to "within the retained horizon" and links to the ADR. `docs/README.md` and `12`'s readiness gate both now name it as a release blocker. **Correctly resolved as a released process** — the underlying decision is still open, which is exactly right for a P0 item that shouldn't be rubber-stamped into a documentation edit. |
| 6a. Split-fence read behavior | `docs/architecture/04-range-lifecycle-and-splits.md` | New "Reads and scans while the parent is fenced" section states the rule per consistency mode, matching 002's proposed rule set almost verbatim. **Correctly resolved.** |
| 6b (problem half). Backup barrier honesty | `docs/operations/backup-and-restore.md` | New paragraph states plainly that the barrier is "held for the entire snapshot creation, upload, and verification interval," names it "an explicit availability cost," and requires operators to monitor barrier age and blocked-operation count. The shorter protocol is explicitly marked not yet accepted. **Correctly resolved** — this is exactly the "document it as a known cost now, redesign later" split 003 and 004 both asked for. |
| 7. Namespace/span vs. range-assignment authorization | ADR 0008 (new) + `09-security-and-transport.md` | ADR 0008 states the same client-policy/peer-capability split 002 and 003 recommended, with its own required invariants and P0 test list, and correctly leaves policy syntax/token format/propagation open. `09`'s prose now matches. **Correctly resolved as a released process**, same pattern as item 4. |
| Minor — status-vocabulary cross-link | `docs/README.md`, `docs/adr/README.md` | Both status tables now cross-reference each other by name ("ADR decision status" vs. the documentation-wide status). **Resolved.** |
| Minor — ADR 0005 read-default wording | `docs/adr/0005-read-consistency-contract.md` | Now reads "the recommended SDK default... when an SDK exposes that choice," and explicitly states the server never chooses on the caller's behalf. **Resolved.** |
| Minor — admission-control error reason | `docs/api/error-model.md` | One sentence added: overload uses `RETRY_LATER` with advisory `retry_after_ms`; no new token. **Resolved.** |

Nothing here required a correction — the applied changes are faithful to what was approved, and in two places (the state-axis combinations, the ADR's non-selection of a mechanism) they show better judgment than the minimum literal ask.

### New findings from this pass

Re-reading the full corpus with the changes in place surfaced a few small things the previous rounds didn't catch, none of them severe:

1. **`docs/README.md`'s release-blocker language only names ADR 0007, not ADR 0008.** The "Initial v1 design boundary" section now says distributed mutation and production-readiness claims are blocked pending ADR 0007. ADR 0008 itself independently states "Public API stabilization and exposed-server production claims remain blocked until the enforcement and propagation model is accepted." That's the same class of claim, made in the ADR but not surfaced at the top level the way ADR 0007's is. A reader skimming only `docs/README.md` would see one blocker, not two.
   **Recommendation:** add ADR 0008 to the same sentence (or an adjacent one) in `docs/README.md`.

2. **`00-system-overview.md`'s tenancy/quotas open-decision note was not touched and doesn't reference ADR 0008.** It still reads "namespace encoding, authentication, and per-tenant limits are not yet specified. They must be fixed before an externally consumable API is frozen" — which is now partially answered (the namespace/span authorization *shape* is decided in principle by ADR 0008, even though policy syntax and quotas remain open). Since `00` is the document that first raises this open decision, and the ownership-table fix in this same round specifically went through the corpus to plant cross-references, this one instance was missed.
   **Recommendation:** add a one-line pointer from `00`'s open-decision note to ADR 0008 for the authorization portion, keeping quotas/tenant-limits explicitly still open.

3. **A newly introduced field-level inconsistency between the two new ADRs.** ADR 0007 has a `**Release impact:**` header line; ADR 0008 doesn't, despite ADR 0008's own "Consequences while proposed" section making an equivalent blocking claim ("Public API stabilization... remain blocked"). Neither `docs/adr/README.md`'s "Conventions" section documents `Release impact` as a standard ADR header field, so it's unclear whether this is a new convention going forward or a one-off. Low severity, but worth a decision either way before a ninth ADR is written and someone has to guess.
   **Recommendation:** either add `Release impact` to ADR 0008 for consistency and document it as a standard optional header field in `adr/README.md`'s conventions, or fold the same information into ADR 0007's prose and drop the special header — either is fine, but pick one.

4. **The corpus now has a working example of a good pattern — "ordinary open decision" vs. "named, ADR-tracked, release-blocking open decision" — that isn't yet applied to other similarly safety-critical open items.** `02-routing-and-control-plane.md`'s "Open decision — discovery and authentication" note (client trust of a bootstrap endpoint list, node authentication) is arguably just as safety-critical as idempotency retention — the document itself says "without that, a client cannot safely distinguish a helpful redirect from a topology spoof" — but it's still a plain open-decision callout, not escalated the way idempotency and authorization now are. Same for `01`'s "Open decision — key/value limits," which gates Raft entry sizing (an ADR 0003 evaluation-gate concern). This isn't a defect in what was just applied — it's a observation that the corpus just proved out a good severity-tiering pattern and hasn't yet gone back to apply it consistently.
   **Recommendation:** not urgent, but worth a pass once ADR 0007/0008 are further along: triage the remaining "Open decision" callouts across the corpus and decide which ones deserve the same release-blocking/dedicated-ADR treatment.

None of these four block anything; they're the kind of small follow-through gaps that show up after a large, otherwise well-executed edit pass.

### What's still outstanding

Everything from 003's Part B (T1–T6) and 004's new finding (N1) remains entirely unapplied to the design — correctly, since neither had an approval verdict until this document. `03-raft-replication-and-membership.md`, ADR 0003, ADR 0004, `05`'s Raft-log-backend note, `08-topology-and-placement.md`, `client-v1.proto`'s `StalenessBound`, and `internal-raft-v1.proto` are all untouched since the last round. Part B of this document gives those items their approval pass now.

---

## Part B — Review of assessment 004

### Verdict

004 is the strongest of the three assessment documents so far. It correctly upholds all six of 003's Part B findings (T1–T6) while sharpening several of them with real technical precision, correctly separates "the direction is right" from "the exact protocol/mechanism is not yet decided" for all three Part A discussion items (A5, A6b, A8) without forcing a premature choice, catches one place where its own predecessor document (003) waved off a real gap too quickly (N1), and independently surfaces a concrete, previously unnoticed inconsistency between an Accepted ADR and a subordinate architecture document (the ADR 0004/`05` Raft-log-backend mismatch). I independently verified the load-bearing factual claims rather than accepting them on 004's word.

### Independent verification of 004's key factual claims

| Claim | Verified against | Result |
| --- | --- | --- |
| ADR 0004 (Accepted) lists `raft_log` as a RocksDB namespace without hedging, while `05` calls the Raft-log backend an open decision | ADR 0004's Decision table includes `raft_log` under "a single node database" with no caveat. `05`: "**Open decision — Raft log backend**: using RocksDB for the Raft log simplifies deployment but couples consensus-log latency/compaction to LSM behavior... V1 must select one." | **Confirmed.** A real, citable status mismatch between an Accepted decision and a document that treats the same question as unresolved. |
| Snapshot transfer uses a separate RPC (`TransferSnapshot`) from ordinary Raft traffic (`Exchange`), so 003's T6 overstated snapshot payloads as an in-stream blocking source | `internal-raft-v1.proto`: `service RaftTransportService { rpc Exchange(...); rpc TransferSnapshot(...); }` — two distinct RPCs. | **Confirmed.** 003's "snapshot-adjacent burst... on the same stream" phrasing is imprecise; snapshot bytes never share `Exchange`. (Whether 003 meant snapshot-adjacent *AppendEntries* traffic rather than snapshot *bytes* is genuinely ambiguous — see the nuance note below — but the correction is factually accurate regardless of which reading was intended.) |
| PreVote and CheckQuorum are complementary Raft extensions, not interchangeable, and 003 treated them as one bundled mitigation | This matches the standard distinction in the Raft literature and production implementations (etcd/raft, TiKV's raft-rs both implement them as separate, independently toggleable mechanisms: PreVote guards against a rejoining partitioned follower's inflated term; CheckQuorum governs leader step-down and lease-style read safety). | **Confirmed as an accurate technical distinction.** 003's T2 did present them as one bundled "disruptive-election defense" ask. |
| `docs/adr/README.md`'s conventions don't document a `Release impact` field | Read directly. | **Confirmed** (also independently found in Part A above). |

### Approval decisions

Same rubric as before: **Approved** — confirmed and ready to move into the design; **To be discussed** — a real product- or evidence-dependent decision remains beneath a confirmed finding, and a documentation edit shouldn't quietly settle it; **Dismissed** — doesn't survive verification. Nothing below is dismissed.

| # | Item | Approval | Next step |
| --- | --- | --- | --- |
| A5 | Metadata range / routing-epoch allocation mechanism | **Approved (process)** | Write the short routing/metadata decision 004 describes: define whether the epoch is the metadata revision itself or a separately allocated value, require atomic publication with the descriptors it advertises, define crash/retry behavior, and prohibit regression/reuse. Retain the V1 single-metadata-range design and use the now-added control-plane churn benchmark plus an accepted reference-topology SLO — not an invented threshold — as the sole trigger for reopening the bigger question. |
| A6b | Backup cut/seal and asynchronous upload | **Approved (process)** | Commission the dedicated backup-coordination ADR/design note 004 scopes (object pinning/ownership, cleanup, topology interaction, manifest closure, restore proof, coordinator-crash handling). Keep the runbook describing and measuring the current full-duration barrier — already done — until that ADR is accepted. Do not adopt the four-phase sketch as final spec. |
| A8 | Configurable failure-domain profiles vs. hard-coded zone requirement | **To be discussed** | The process step (commission a topology-profile ADR) is approved. The substance — whether Stoneforge supports rack/host-level RF=3 for on-prem deployments, and under what advertised failure tolerance — is a product-scope decision for the team, not something this review chain should settle by itself. |
| T1 | Current-term commit required before ReadIndex-based linearizable reads | **Approved** | Update `03` and ADR 0005 with the explicit leader-readiness precondition; define reject-vs-defer behavior (`RETRY_LATER` is sufficient per 004); make readiness observable; add the post-election P0 fault test. |
| T2 | PreVote (or equivalent) as a Raft-library evaluation gate; CheckQuorum evaluated separately | **Approved, with a wording note** | Add the gate to ADR 0003 and the partition-heal fault-injection case. Note: 004 characterizes 003's "must never happen" oracle as "too absolute," but 003's oracle was already scoped to "*unnecessary* leader step-down with an *active healthy* leader" — it already excluded the legitimate-term/quorum-loss cases 004 is worried about. The correction to *separate* PreVote from CheckQuorum is the substantive, valuable part and is fully adopted; the "too absolute" framing of the oracle itself is a minor overstatement that doesn't change what gets built. |
| T3 | Joint-consensus phase vs. descriptor-generation/`raft_configuration_id` mapping | **Approved** | Correctly downgraded from "gap" to "ambiguity requiring specification" — no evidence of a demonstrated client-visible safety failure exists, and 004 is right to say so. Specify the six items it lists (source of truth for `ConfigJoint`/`ConfigFinal`, `raft_configuration_id` meaning/timing, per-phase descriptor content, generation/epoch advance timing, what a matching client generation proves mid-change, and crash/retry reconciliation) in `02`/`03`. |
| T4 | Peer-dispatch layering: transport identity/version/target validation vs. consensus-adapter delivery vs. range/snapshot authorization | **Approved, with a wording note** | Adopt the fuller three-layer contract 004 specifies — it's a real improvement over 003's single-sentence fix. Note: 003's original recommendation was already scoped specifically to `descriptor_generation`/`routing_epoch` (not a claim that *no* field should ever gate delivery), so "too broad" slightly overstates the correction needed; the added specificity (naming which fields still must gate — cluster identity, restore epoch, protocol version, tombstone/removal fencing) is what actually matters and is fully adopted. |
| T5 | Shared-RocksDB I/O fairness, plus the ADR 0004/`05` status reconciliation | **Split: Approved (reconciliation) / To be discussed (mechanism)** | The ADR 0004 vs. `05` status mismatch is a pure documentation-consistency fix — approved outright, do it now (either supersede/amend ADR 0004 to mark the Raft-log backend as still open, or accept a decision and update `05` to match). The actual I/O-isolation mechanism (bounded per-range queues, admission quotas, a dedicated Raft-log engine, device isolation) correctly stays pending benchmark evidence per 004's own recommendation — don't pick one yet. |
| T6 | Bounded queues / fair scheduling within the multiplexed `Exchange` stream | **Approved, with a correction accepted** | The snapshot-RPC-separation correction is accurate (verified above) and is adopted. The core finding — one ordered stream risks head-of-line blocking a cold range's heartbeats behind a hot range's bulk AppendEntries traffic — stands independent of that correction. Specify envelope/batch size caps, bounded queues, and a control-message fast path or priority scheme; add the hot/cold interference test. |
| N1 | `BOUNDED_STALENESS.max_age_ms` has no defined time source / event model | **Approved** | A genuinely new, well-argued finding that correctly identifies a gap 003 dismissed too quickly by assuming a purely self-referential (single-node, single-clock) interpretation without stating that assumption as a choice. Either narrow the guarantee to "time since this replica last observed sufficiently recent leader/commit evidence" (clock-independent, weaker) or define an explicit clock-skew/delay model that supports true value-age semantics (stronger, cross-node). Either is acceptable; leaving it undefined is not. Specify before `BOUNDED_STALENESS` is treated as a stable contract. |
| Minor | "The leader and a quorum of voters" wording in `06` | **Approved** | Reword to "the leader, counted among a quorum of voters" to remove the misreadable implication that the leader's ack is additional to, rather than part of, the majority. |

No item is dismissed. The two "wording note" entries (T2, T4) are the only places I'd push back on 004's own framing — in both cases 004's *correction* is still adopted, because the added technical content is genuinely better than what 003 shipped; only 004's characterization of 003's original wording as more absolute/broad than it actually was is slightly overstated. This is the same low-stakes pattern found between 002 and 001, and between 003 and 002 — each assessment in this chain has been highly accurate on substance and only mildly uncharitable, once, in its framing of its predecessor.

### Scope check: does 004 overreach?

No. Its "Approval boundary" section is, if anything, more conservative than 002's or 003's — it explicitly refuses to select the epoch-allocation algorithm, accept the backup protocol, replace the topology policy, decide the generation-bump timing, choose a Raft library/transport scheduler/storage backend, define the bounded-staleness time model, or freeze any wire field, leaving all of those to their own future ADRs with consequences and tests. That's the correct scope for a document one layer removed from the design.

---

## Part C — Final scores

### Score for assessment 004

**8.8 / 10** — the best-calibrated of the three assessment documents in this chain.

| Dimension | Score | Basis |
| --- | --- | --- |
| Factual accuracy | 9.5 / 10 | Every checked claim (ADR 0004/`05` mismatch, `TransferSnapshot` separation, PreVote/CheckQuorum distinction) verified true independently. |
| Calibration / proportionality | 9 / 10 | Correctly downgrades T3 from "gap" to "ambiguity," correctly separates "commission the ADR" (approvable now) from "accept the mechanism" (not yet) for all three Part A items. |
| Fairness to review 003 | 8 / 10 | Mostly fair; the T2 and T4 "too absolute / too broad" characterizations are mild overstatements of what 003 actually wrote, in the same low-stakes way 002 was slightly uncharitable to 001's Finding 1. |
| New value added independent of correcting 003 | 9 / 10 | N1 is a genuinely new, correctly-argued finding; the ADR 0004/`05` mismatch is an independently discovered, concrete, checkable inconsistency. |
| Actionability | 9 / 10 | The staged A/B/C plan and the explicit approval boundary are concrete and correctly sequenced (contract blockers first, consensus/transport readiness second, scope/scale/storage engineering third). |

### Design score, current state

**8.0 / 10**, up from 7.4 in review 003. This is real, verified progress, not a reassessment of the same evidence: five of seven previously-scored dimensions improved because the underlying documents actually changed, not because the standard moved.

| Dimension | 003's score | Now | Why |
| --- | --- | --- | --- |
| Architectural soundness | 9 | 9 | Unchanged — was never in question. |
| Safety-critical completeness | 6 | **7** | The idempotency gap is now a structured, tracked, release-blocking ADR with required invariants and a P0 test list, rather than an aside — a real process improvement even though the underlying mechanism is still correctly undecided. T1/T3 (protocol-level gaps) remain unresolved in the actual documents, capping this below 8. |
| Cross-document consistency | 6 | **8** | Ownership table, five-axis model, and admin API/proto sync are all verified fixed. Docked for the small follow-through gaps found in Part A (ADR 0008 not cross-referenced from `docs/README.md` and `00`, the `Release impact` field inconsistency). |
| Operational and failure-handling design | 7.5 | **8.5** | The backup barrier is now honestly documented as a real, monitored availability cost with an explicit "not yet accepted" path to something better — exactly the right way to carry a known limitation before it's fixed. |
| Testing / verification strategy | 8.5 | 9 | Correctness matrix and fault-injection plan gained six and five new rows respectively, directly traceable to the approved findings. Still missing the T1/T2/T3/T6/N1 test cases queued by this round. |
| API / wire contract design | 7 | **7.5** | The authorization boundary (ADR 0008) is now a clean, well-specified split even though implementation details remain open. T4/T6 wire-level gaps are unresolved. |
| Scope and boundary clarity | 7 | 7 | Unchanged — A8 is correctly still an open product question; nothing in `08` has changed. |
| Consensus/protocol-level depth | 6.5 | 6.5 | Unchanged — T1/T2/T3/T5/T6/N1 are all now well-specified and approved for action, but none have been applied to `03`, ADR 0003, ADR 0005, ADR 0004, `05`, or the protos yet. This is the dimension most of the next round of work should target. |

## What should happen next

This round's approvals hand back a concrete queue, already staged by 004 and endorsed above:

1. **Stage A (contract blockers):** T1's ReadIndex precondition in `03`/ADR 0005; N1's bounded-staleness time-source decision; the A6b backup-coordination ADR (while keeping the current honest runbook).
2. **Stage B (consensus/transport readiness):** T2's PreVote gate in ADR 0003; T4's three-layer peer-dispatch contract; T6's bounded-queue/fairness spec; T3's descriptor-generation/`raft_configuration_id` mapping.
3. **Stage C (scope, scale, storage):** A5's epoch-allocation mechanism (measure via the churn benchmark before redesigning); A8's topology-profile product decision; the ADR 0004/`05` reconciliation plus T5's I/O-isolation mechanism (benchmark first).
4. **Small follow-through (this document):** cross-reference ADR 0008 from `docs/README.md` and `00`; resolve the `Release impact` field convention question; consider triaging other equally safety-critical "Open decision" callouts (discovery/authentication in `02`, key/value limits in `01`) for the same release-blocking treatment now that the pattern exists.

None of this blocks the items already shipped. The design is materially better-specified than it was two rounds ago, and every open item remaining has a named owner document and a clear next step rather than sitting as an implicit assumption.
