# Review of assessment 002, and a deep technical review of the design

> **Status:** review, for approval alongside 001 and 002. This document does not change the Stoneforge design by itself.

- **Documents covered:** [001 — end-to-end design review](001-end-to-end-design-review.md), [002 — assessment of review 001](002-assessment-of-end-to-end-design-review.md), and `docs/` directly.
- **Date:** 2026-08-29
- **Purpose:** (A) independently verify assessment 002 against the source documents and judge whether its corrections and dispositions hold up; (B) do the deep, protocol-level technical pass that 001 did not attempt — 001 was almost entirely a *semantic/structural* review (documentation consistency, ownership, vocabulary drift). This document checks distributed-systems correctness claims in the design itself, independent of how well the documents agree with each other.

---

## Part A — Review of assessment 002

### Verdict

Assessment 002 is high quality and, on the specific points where it disagrees with review 001, it is right more often than it is wrong. It correctly caught a real citation error (a claim attributed to the wrong document), a real undercount (three lifecycle axes instead of four), and one place where 001 was too charitable rather than too harsh (the backup barrier). It also correctly caught two places where 001's own praise was unsubstantiated (the "every architecture document has a status banner" claim, and the un-evidenced "20+ documents" figure). Re-reading the source documents independently confirms all of these.

I did find two places where 002's own framing is worth a small pushback, noted below. Neither changes its disposition table.

### Independently re-verified corrections (accepted)

I re-read the cited primary sources myself rather than taking 002's word for it. All of the following check out:

| 002's correction | Verified against | Result |
| --- | --- | --- |
| The "a future ADR may remove the global epoch" sentence is in `02-routing-and-control-plane.md`, not ADR 0002 | ADR 0002's "Open implementation choices" lists only bootstrap layout, cache TTLs, split/merge workflow, and reconfiguration algorithm — no epoch-removal language. `02`'s "Generation and epoch acceptance rule" section closes with exactly that sentence. | **Confirmed.** 001 misattributed this. |
| `03-raft-replication-and-membership.md`'s state diagram uses `Removed`, not `Tombstoned`, for a fully-removed replica | The diagram reads `Draining --> Removed: final config excludes replica` / `Removed --> [*]`. `Tombstoned` never appears in `03`. | **Confirmed.** 001 overstated vocabulary overlap between `03` and `07`/`08`. |
| There is a fourth, independent lifecycle axis: range-level state in `04` (`Serving → SplitPreparing → SplitFenced → Retiring → Tombstoned`) | `04`'s state diagram is a distinct entity (the range, not the replica or the node) with its own five-state machine. | **Confirmed, and this is a genuine improvement on 001's Finding 2** — the range axis is real and 001 missed it entirely. |
| The backup barrier is documented as held for the *entire* upload, not just a brief metadata cut, and 001's charitable reading is not supported by the text | `operations/backup-and-restore.md`: "*After every object is uploaded and verified, the coordinator commits the immutable manifest as Complete **and releases the barrier**.*" | **Confirmed, and 002 is right that this makes the concern more serious than 001 stated**, not merely unclear. |
| `admin-v1.proto` exposes range identifiers to clients via routing metadata, so calling ranges "purely internal" (001's phrasing, roughly) overstates their invisibility | `client-v1.proto`'s `RequestHeader`/`ResponseHeader`/`RangeDescriptor` and the `LookupRange` RPC put `range_id` directly in the client wire contract. | **Confirmed.** 002's distinction — ranges are visible *routing* identifiers but poor *authorization* identifiers — is the more precise framing. |
| `08-topology-and-placement.md` already has an explicit `UnsafeTopology` warning for single-node/co-located deployments, so 001 overstated that the limitation was "never named" | `08`: "...must surface an `UnsafeTopology` warning rather than report a healthy production quorum." | **Confirmed**, though narrowly: that sentence covers single-node/co-located placements specifically, not the broader "2 zones, several hosts each" case 001's Finding 8 was actually about. 002's own proposed fix (a configurable failure-domain level, not just `zone`) correctly targets the part of the gap that really is unaddressed. |
| Docs `01`–`05` rely on the corpus-level disclaimer rather than each carrying its own "not yet implemented" banner | Only `00` has an explicit `> **Status:**` callout among `00`–`05`; `01`, `02`, `03`, `04`, `05` open directly with content. `06`–`12` each carry an explicit per-document status line. | **Confirmed.** 001's verdict overstated this as uniform practice across "every architecture doc." |
| The "20+ documents" figure for generation/epoch terminology reuse was asserted, not counted | 001 never shows a count. | **Confirmed as unsupported.** Fair to call this praise inflation; it should have been "the majority of the architecture, ADR, and API documents," which is defensible, rather than a specific unverified number. |

### Approval decisions

Each of 002's findings gets an explicit disposition here: **Approved** means it's confirmed and ready to move into the design documents as-is; **To be discussed** means part of it is confirmed but a real open decision (product-scope or implementation-mechanism) sits underneath it and shouldn't be resolved by documentation edit alone; **Dismissed** means it doesn't survive verification. Nothing below was dismissed — every finding 002 raised had at least a valid core.

| # | Finding | Approval | Next step |
| --- | --- | --- | --- |
| 1 | Documentation ownership table | **Approved** | Update the table: split the "Placement and repair automation" row into placement (`08`) and repair (`07`); add explicit rows for `04` (range lifecycle/splits), `09` (security/transport), `10` (failure responses). |
| 2 | Lifecycle state models (node / replica-membership / replica-health / range) | **Approved, with amendment** | Confirmed as four independent axes, not three — but a fifth (operation-record state, see below) also exists. Draft the unifying state-model section around **five** axes, not four. |
| 2a | *(addendum, not in 002)* Fifth lifecycle axis — operation-record state (`admin-v1.proto`'s `OperationState`) | **Approved** | Fold into the same state-model section as item 2; this axis tracks control-plane workflows (drain/repair/split/backup/restore), not a node, replica, or range. |
| 3 | Admin API prose vs. `admin-v1.proto` drift | **Approved** | Make the proto the method-list authority; trim `06`'s prose to a non-exhaustive pointer rather than a hand-maintained list. |
| 4 | Idempotency retention window and dedup-table GC | **Approved** | Commission a dedicated idempotency ADR before any distributed-write implementation begins. Treat as a release blocker, not a routine open decision — this is the highest-priority item across both reviews. |
| 5 | Metadata range / global routing-epoch scaling | **To be discussed** | The citation fix (the epoch-removal note is in `02`, not ADR 0002) and the "measure before redesigning" direction are approved outright. But 002's claim that epoch assignment is "not necessarily a second serialization point" assumes an implementation mechanism the docs never actually commit to — that assumption shouldn't be written into any document as settled fact until the epoch-allocation mechanism itself is decided. |
| 6a | Read/scan behavior during `SPLIT_FENCED` is unspecified | **Approved** | Add the conservative rule set 002 proposed to `04`; add fence-window read/scan cases to the fault-injection plan. |
| 6b | Backup barrier is held for the full upload, not a brief cut | **Approved (problem)** / **To be discussed (proposed fix)** | The problem itself is confirmed and more serious than 001 originally scored it — document it as a known availability cost immediately. The specific four-phase (cut/seal → release fence → async upload → commit manifest) redesign is the right direction but is itself a nontrivial protocol change (e.g., snapshot-object retention between "seal" and "upload complete" needs its own correctness argument) — scope it as a short design note or ADR before treating it as final wire-level spec. |
| 7 | Namespace-scoped vs. range-scoped authorization | **Approved** | Fold into the same ADR track as item 4: client-facing authorization policy is namespace/span-based; peer capability checks stay range-assignment-based. State both explicitly in `09`. |
| 8 | Three-zone topology as the only named production profile | **To be discussed** | The correction itself is accurate as far as it goes — `UnsafeTopology` already exists for the single-node/co-located case. Whether Stoneforge should also support a configurable failure-domain level (e.g., rack/host, not only zone) for on-prem or smaller deployments is a product-scope decision, not something a documentation fix should quietly settle. |
| Minor | Cross-link documentation status vocabulary and ADR decision-status vocabulary | **Approved** | Add one cross-reference sentence to both README status tables. |
| Minor | ADR 0005: "recommended SDK default," not an implied server default | **Approved** | Reword ADR 0005's Direction paragraph to match `01`'s more careful phrasing. |
| Minor | Admission-control overload maps to `RETRY_LATER`; no new reason token needed | **Approved** | Add one clarifying sentence to `api/error-model.md`. |

### Where 002 itself could go slightly further, or is a bit uncharitable

These are the rationale behind the "To be discussed" and amended items in the approval table above; none of them change a Finding's approval status on their own.

- **Finding 1 pushback:** 002 frames 001's Finding 1 as "too strong if interpreted as requiring one row per file." Re-reading 001's actual text, it lists missing *concepts* (placement policy, security model, failure-response reference), not missing files as such — the "missing from the table entirely: 04, 07, 08, 09, 10" phrasing is shorthand for "the concepts these five documents solely own have no authority entry," not a demand for a 1:1 row-per-file table. 002's rebuttal is a reasonable clarification but is aimed slightly more at a strawman reading than at what 001 actually argued. This doesn't change the disposition (both land on "fix the table"), so it's a low-stakes note, not a correction.
- **Finding 5 nuance:** 002 asserts the global routing epoch "can be assigned from that same committed [metadata Raft] ordering; it is not necessarily a second serialization point." That's a *plausible* implementation, but it is not something the documents actually commit to — epoch-allocation mechanism is nowhere specified, so 002 is making a favorable assumption about an open implementation choice, not citing a decided one. The underlying scaling concern both documents agree is real (a single metadata range is one serialization domain for all control-plane mutations) stands regardless of how the epoch itself is allocated. Worth flagging so the "not necessarily a second serialization point" line isn't read as more settled than it is.
- **Missing fifth axis:** 002 corrects 001's Finding 2 from three lifecycle axes to four (adding the range-level axis from `04`), but there is in fact a fifth: **operation-record lifecycle**, defined in `admin-v1.proto`'s `OperationState` (`PENDING, RUNNING, PAUSED, NEEDS_OPERATOR, COMPLETE, FAILED, CANCELLED`) and referenced throughout `06`, `07`, `08`, and `12` (drains, repairs, splits, backups, and restores are all "durable operation records" with their own state). This is a distinct entity again — not a node, not a replica, not a range — tracking the lifecycle of a *control-plane workflow*. 002's four-axis model should be a five-axis model. This is picked up as its own item in Part B below.

### Scope check: does 002 overreach anywhere?

No disposition in 002's table looks disproportionate to its own evidence. The P0/P1/P2/P3 priority assignments are consistent with the severity each finding actually demonstrates (e.g., idempotency retention correctly stays P0; admin API prose drift correctly stays a P2 documentation fix rather than being inflated into a design flaw). The "Approval boundary" section is appropriately conservative — it explicitly declines to let assessment approval double as approval of the *content* of a future idempotency or authorization ADR, which is the right scope discipline for a document that is itself one layer removed from the design.

---

## Part B — Deep technical review

001 was a semantic/documentation review: does the corpus agree with itself, is authority assigned correctly, is prose consistent with the wire contracts. It did not evaluate whether the *protocols themselves*, as specified, are correct distributed-systems designs. This section does that — checking the design against known Raft/multi-Raft/LSM engineering pitfalls, independent of whether the documents are internally consistent about them.

### T1. ReadIndex safety after a leadership change is asserted but its precondition is never stated

`03-raft-replication-and-membership.md` states two facts in different places without connecting them:

1. "A leader must first commit an entry in its own term before relying on prior-term entries for normal commitment rules."
2. "For a `LINEARIZABLE` read, the leader performs ReadIndex/quorum confirmation in its current term, obtains a safe committed index, waits until its state machine has applied through that index, then reads."

This is the single most important safety detail in the Raft ReadIndex protocol, and the document states the general rule (1) without ever drawing the specific, well-known conclusion: **a newly elected leader must not serve any ReadIndex-based linearizable read until it has committed at least one entry (typically a no-op) in its own term.** Without that no-op, a fresh leader's locally-known `commitIndex` can be stale or simply wrong — the leader cannot prove which of the entries it inherited are actually committed until it has committed something itself in the new term, because commitment is only safely inferred for entries in the leader's current term. Serving ReadIndex before that point risks a linearizable read observing a state that is not actually guaranteed committed. This is exactly the failure mode the Raft dissertation (cited elsewhere in this same document) calls out, and it is the reason production Raft implementations (etcd/raft, TiKV's raft-rs) explicitly gate ReadIndex on "has this term committed an entry yet."

**Recommendation:** add the explicit precondition to `03` (and to ADR 0005, which owns the read-consistency contract): a leader must reject or defer `LINEARIZABLE` reads until it has committed an entry in its current term. Add a fault-injection scenario for "linearizable read requested immediately after leader election, before any write in the new term."

### T2. No PreVote/CheckQuorum-equivalent is specified, and disruptive rejoin after partition isn't in the failure catalogue

A well-known Raft pitfall: a replica that is partitioned from its group (but still alive) will keep incrementing its term and calling elections it can't win, since it never hears from a leader. When the partition heals, that replica's inflated term can force a legitimate, healthy leader to step down and trigger an unnecessary re-election — a live availability hit with no benefit, and the reason PreVote (and, separately, leader CheckQuorum/lease validation) exist in essentially every production Raft implementation.

Neither `03-raft-replication-and-membership.md` nor ADR 0003's evaluation gates mention this. ADR 0003's six gates (restart correctness, snapshot/compaction safety, backpressure, membership/leader-transfer, deterministic-fault testability, license/maintenance posture) are a reasonable checklist but have no gate for "does the candidate library support PreVote or an equivalent disruptive-election defense." `10-failure-scenarios.md`'s "Network partition" row describes the majority/minority split correctly but says nothing about the healed-partition rejoin case. This is a real gap: it's entirely possible to pick a Raft library that satisfies all six stated gates and still be exposed to unnecessary leader churn on every partition heal, because none of the gates ask about it.

**Recommendation:** add a seventh evaluation gate to ADR 0003 (disruptive-election defense, e.g. PreVote and/or leader CheckQuorum), and add "partition heals, minority replica rejoins with an advanced term" as its own row in the fault-injection catalogue (`testing/fault-injection-plan.md`) with an explicit "must never happen: unnecessary leader step-down with an active healthy leader" oracle.

### T3. The relationship between two-phase joint consensus and the descriptor-generation fence is unresolved, and either choice leaves a gap

`00-system-overview.md` and `02-routing-and-control-plane.md` both state that `descriptor_generation` fences changes to a range's "ownership, bounds, **membership**, and serving state." `03` separately specifies that a voter-set change is a *two-commit* Raft protocol: `ConfigJoint(old, new)` commits first (majority of both sets required from that point), then `ConfigFinal(new)` commits later. Neither document states **at which of those two commits the descriptor generation actually advances.**

Both choices leave a real gap:

- If generation only advances at `ConfigFinal`, then during the joint-consensus window the *actual* quorum requirement has changed (a write now needs majority-of-both-sets, not majority-of-old-set), but a client still holding the pre-change generation is told by the acceptance rule that "the matching generation proves... membership... unchanged" — which is no longer true for quorum purposes, even though it's still true for the client's own read/write path (which doesn't need to know about voter internals). This is probably *safe* in practice (client requests don't depend on which specific voters form the quorum), but the documents state the invariant in a way ("generation proves membership... unchanged") that is not literally true during this window, and nothing explains why that's acceptable.
- If generation advances twice (once per phase), that's never described anywhere, and every other document that talks about descriptor generation talks about it as a single per-change increment, not a two-step one tied to Raft's internal joint-consensus phases.

**Recommendation:** state explicitly, in `02` or `03`, whether `descriptor_generation` is a metadata-range-visible concept only (bumped once, after the whole membership workflow finalizes, precisely because voter-set identity isn't part of what client requests need to fence on) — which is probably the right answer — and adjust the "membership" wording in the generation-fencing invariant so it's clear it means *range membership in the routing sense* (which replicas can serve on behalf of the range) rather than *Raft voter-set membership* (an internal consensus detail). Right now the same word does double duty and the text doesn't disambiguate.

### T4. Transport-layer descriptor/epoch fencing on `RaftEnvelope` risks conflating two different fencing domains

`internal-raft-v1.proto`'s `RaftEnvelope` carries `descriptor_generation` and `routing_epoch` on every peer-to-peer Raft message, not just on client requests. This is a meaningful design choice the architecture docs never explain: **does a receiving replica validate these fields before handing the envelope's payload to the consensus adapter, or are they informational/diagnostic only at that layer?**

If they gate delivery to the adapter (the same way they gate client requests per `02`'s acceptance rule), there is a real liveness hazard: Raft's own protocol (elections, log replication, catch-up) must be allowed to proceed based on Raft's own state (term, log) regardless of whether a peer's view of the *range directory* is current — that's the entire point of separating "consensus adapter" from "range router / descriptor cache" as distinct modules in ADR 0001. A replica that is behind on directory state (e.g., during a pending split or membership change) still needs to receive `RequestVote`/`AppendEntries` from its peers to catch up; if those envelopes are dropped at the transport layer for carrying a stale `descriptor_generation`, the replica could be unable to ever catch up (it can't learn the new generation without processing Raft traffic, but it can't process Raft traffic without the new generation) — a deadlock the client-facing fencing rule was never meant to create.

The docs' own module boundaries (ADR 0001: "Consensus adapter — isolates the selected Raft library from range state-machine code") imply these fields should be *advisory/diagnostic* at the transport layer for peer traffic, with the range state machine (not the transport) deciding what to do with a stale-generation Raft message. But no document says this, and the two fields being present in `RaftEnvelope` at all invites an implementer to fence on them the same way `02` says to fence client requests.

**Recommendation:** add one sentence to `03` or `09` stating explicitly that `descriptor_generation`/`routing_epoch` on internal Raft envelopes are diagnostic/routing hints for the transport layer (e.g., to route the envelope to the correct local replica instance), never a gate on whether the payload reaches the consensus adapter. Add a fault-injection case: "peer Raft traffic continues and permits replica catch-up even when the receiving replica's local descriptor generation is stale."

### T5. One shared RocksDB instance per node is a noisy-neighbor risk for Raft persistence latency, and it's only addressed as a capacity problem, not an I/O fairness problem

`04-rocksdb-layout-and-durability.md` and `05-storage-and-recovery.md` put `data`, `raft_log` (if RocksDB-backed), `raft_meta`, `range_meta`, and `snapshots` for **every range hosted on a node** into namespaces of **one RocksDB database per node**. `references.md` itself cites TiKV's Raft Engine specifically as "motivation to isolate Raft persistence behind an abstraction" — i.e., the project is aware that co-locating the Raft log with general state-machine data in one LSM engine is a known source of tail-latency coupling (a large compaction or write stall triggered by one busy range's `data` writes can delay the fsync a completely unrelated range's `raft_log` write is waiting on, since they share the same WAL/write path in one DB instance).

`05` addresses this only as a *capacity* accounting problem ("independent disk-capacity accounting for Raft log, RocksDB WAL, SST files, snapshots... Letting any one consume the volume... turns a controlled unavailability event into recovery ambiguity") and as an *open decision* about which engine backs the Raft log at all. Neither treats it as an *I/O scheduling/fairness* problem: even with a dedicated Raft-log backend chosen, if it's still one physical device and one write path shared across all ranges on a busy node, one range's write/compaction load can still inflate `AppendEntries`-ack latency for every other range on that node — which, combined with T2's missing disruptive-election defense, is a plausible mechanism for *self-inflicted* leader churn under load, not just an externally caused one.

**Recommendation:** the "Open decision — Raft log backend" note in `05` should explicitly include I/O isolation/fairness (not just fsync/truncation semantics) as a decision criterion, and `12-operations-and-slo.md`'s admission-control section should add a per-range or per-write-path fairness/priority mechanism (it already prioritizes "heartbeats and quorum progress... over bulk snapshot traffic" as resource *classes* — the same prioritization principle needs to extend to ordinary foreground writes from one busy range versus Raft-critical writes from another idle one, sharing the same engine).

### T6. No priority or fairness mechanism is specified *within* the single multiplexed Raft transport stream

`internal-raft-v1.proto` deliberately multiplexes "bounded Raft traffic for many ranges" over **one** bidirectional `Exchange` stream per node pair, rather than one HTTP/2 stream per range (which gRPC/HTTP2 would support natively). That's a defensible choice — it avoids the per-connection overhead and stream-count limits of thousands of independent gRPC streams — but it reintroduces application-level head-of-line blocking that HTTP/2's native multiplexing exists specifically to avoid: a large `AppendEntries` batch or snapshot-adjacent burst for one busy range can sit ahead of a time-critical heartbeat or `RequestVote` for a completely unrelated, otherwise-idle range on the same stream, if there's no in-stream prioritization.

`12-operations-and-slo.md` states the right *principle* ("Heartbeats and quorum progress receive priority over bulk snapshot traffic") but that's described as a resource-budget/admission-control concept, not as a framing/ordering rule for messages already sharing one wire-level stream. Nothing in the transport design (`internal-raft-v1.proto` or `03`) says how, or whether, that priority is enforced *inside* the multiplexed stream itself.

**Recommendation:** state explicitly whether heartbeats/elections are prioritized within the `Exchange` stream (e.g., a separate small-message fast path, interleaving rules, or a second stream reserved for control traffic) and add a fault-injection/perf scenario: sustained large AppendEntries/snapshot traffic for one hot range on a node, measuring heartbeat/election latency for a cold range sharing the same peer connection.

### Additional, smaller technical observations (not scored as findings)

- **Genuinely correct calls worth crediting:** prohibiting a custom RocksDB comparator (`01`), never comparing Raft indexes across ranges (stated repeatedly, including in the backup design), and fencing snapshot/repair workers with an `operation_lease_epoch` carried on every chunk (`internal-raft-v1.proto`) rather than trusting wall-clock timeouts alone — these are all specifically the *right* answers to well-known multi-Raft/LSM pitfalls, and their consistent, repeated application across documents is a real (and this time, specifically evidenced) strength.
- The `BOUNDED_STALENESS` mode's `max_age_ms` bound is meaningful only insofar as a replica's notion of "age" is self-referential (computed against its own local clock at both write and read time); the docs never need cross-node clock synchronation for this to be correct, which is good, but it's worth stating that explicitly somewhere near ADR 0005 so a future implementer doesn't assume NTP-grade skew bounds are a correctness requirement for this mode (as opposed to `LINEARIZABLE`, which correctly avoids clock dependence entirely by using ReadIndex instead of leases).
- `06-control-plane.md`'s phrase "the leader and a quorum of voters durably acknowledge" is slightly ambiguous — it can be misread as requiring the leader's ack *in addition to* a majority of followers (over-strict), rather than the standard meaning where the leader's own persisted copy counts toward the majority. Worth a one-word tightening ("the leader, counted among a quorum of voters, ...").

---

## Combined score

Two separate things are being scored here: the quality of assessment 002 as a review artifact, and the effect of everything in this document (002's corrections plus the new Part B findings) on the design's own score from review 001.

### Score for assessment 002

**8.6 / 10** — a rigorous, well-sourced meta-review that changed conclusions with evidence rather than assertion.

| Dimension | Score | Basis |
| --- | --- | --- |
| Factual accuracy of corrections | 9 / 10 | Every specific correction checked (misattribution, vocabulary overlap, axis count, backup severity, banner-coverage claim) verified true on independent re-reading. |
| Calibration / proportionality | 9 / 10 | Priorities (P0–P3) match the severity each finding actually demonstrates; the idempotency finding correctly stays P0, prose drift correctly stays low-priority. |
| Fairness to the original review | 8 / 10 | Mostly fair; Finding 1's rebuttal leans slightly toward a stronger reading of 001 than 001 actually argued (see Part A). |
| Completeness | 8 / 10 | Caught a real fourth lifecycle axis; missed a fifth (operation-record lifecycle, Part A). |
| Actionability of proposed fixes | 9 / 10 | The backup cut/seal-then-async-upload redesign and the namespace/span-vs-range-assignment authorization split are concrete, implementable, and correctly scoped as needing their own ADRs rather than being resolved inline. |

### Revised design score (supersedes 001's 8.0 / 10)

**7.4 / 10.** The direction of travel is down from 001's original 8.0, for two independent reasons: assessment 002 correctly hardened the backup-barrier concern from "unclear wording" into "a real, currently-specified availability cost," and this document's Part B surfaces six protocol-level completeness gaps that 001's semantic review had no way to catch. None of these are evidence of a wrong architecture — they're missing pieces in an otherwise coherent one, in a design that has not yet been implemented and is honest about that fact.

| Dimension | 001's score | Revised | Why it moved |
| --- | --- | --- | --- |
| Architectural soundness (range/Raft/fencing model) | 9 | 9 | Unchanged; 002's corrections refined the model's description, they didn't weaken it. |
| Safety-critical completeness | 7 | **6** | T1 (ReadIndex-after-election precondition) and T3 (generation-bump timing across joint consensus) are additional safety-adjacent specification gaps beyond the idempotency issue already counted here. |
| Cross-document consistency | 6 | 6 | Unchanged in net; 002 both validated and refined this finding in roughly equal measure. |
| Operational and failure-handling design | 9 | **7.5** | The backup barrier is now understood to be a real, currently-documented long-hold design, not a wording ambiguity — a more material finding than 001 scored it as. |
| Testing / verification strategy | 9 | 8.5 | Still the strongest area, but the fault-injection catalogue is missing scenarios for T1, T2, T3, and T6, identified only in this document. |
| API / wire contract design | 8 | **7** | T4 (fencing-field layering ambiguity on `RaftEnvelope`) and T6 (no in-stream priority) are concrete wire-protocol gaps the proto files don't resolve. |
| Scope and boundary clarity | 7 | 7 | Unchanged; 002's nuance on Finding 8 roughly offsets — the docs address more of this than 001 credited, but the core "which failure-domain level" question is still open. |
| **Consensus/protocol-level depth** *(new dimension)* | — | **6.5** | New dimension introduced by Part B. Solid fundamentals (ReadIndex over leases, joint consensus, opaque adapter isolation, lease-fenced repair workers) but several well-known Raft/multi-Raft subtleties (T1, T2, T5, T6) are never addressed.

## What should actually happen next

This document does not ask for a redesign. It asks for six additions to already-existing documents (mostly `03`, ADR 0003, `05`, `12`, and the fault-injection plan) and, combined with 002's proposed changes, a slightly different priority order:

1. Everything 002 already marked Stage A (idempotency ADR, namespace/span authorization, split-fence read behavior, backup phase redesign) — unchanged, still first.
2. Add T1 and T3 to that same stage: both are about what a client-visible guarantee (`LINEARIZABLE` correctness; generation fencing "membership") actually means at the protocol level, which is the same class of gap as the Stage A items.
3. Add a seventh ADR 0003 evaluation gate (T2) before a Raft library is selected — this is cheap to add now and expensive to discover after a library is already chosen.
4. T4, T5, and T6 can follow in 002's Stage B/C alongside the lifecycle-axis and ownership-table cleanup — they're real, but none of them block writing the ADRs that unblock everything else.
