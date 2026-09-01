# Review of assessment 006, and an approval pass on the Proposed ADRs

> **Status:** approved and applied. Part A approves the assessment/disposition work described here; it does not accept the unresolved mechanisms or product choices commissioned by ADRs 0007–0014.

- **Documents covered:** [006 — assessment of review 005, open decisions](006-assessment-of-review-005-open-decisions.md), the applied diff against `docs/` since review 005 (ADR 0009–0014 created; `docs/README.md`, `00`, `02`, `03`, `05`, `06`, `07`, `08`, `09`, `12`, both proto files modified), and every ADR currently listed in `docs/adr/README.md`.
- **Date:** 2026-08-31
- **Purpose:** (A) verify assessment 006 against what was actually applied, and give it the same Approved/To-be-discussed treatment as 003 gave 002 and 005 gave 004. (B) At the user's direction, this round does **not** re-review the design end to end again. Instead it gives every currently **Proposed** ADR an explicit recommendation — **Approve** (ready to move to Accepted) or **not approved**, with the specific feedback needed to get there.

---

## Part A — Review of assessment 006

### Verdict

006 is the most disciplined of the assessment documents so far, and it holds up on independent verification. Its central judgment — that A5, A6b, T3, T5, N1, and (implicitly) A8 should each become their own commissioning ADR rather than being resolved inline or left as bare prose callouts — is exactly what was built, and built well. I checked the actual result, not just 006's description of what should happen.

### Verification of what 006 asked for against what exists

| 006's recommendation | Verification | Result |
| --- | --- | --- |
| Commission ADR 0009 for routing-epoch allocation, keep V1 design meanwhile | ADR 0009 exists, correctly scoped ("this proposed ADR does not select between them"), and `02` now links to it while preserving the "future superseding ADR" language for epoch removal. | **Confirmed, done well.** |
| Commission ADR 0010 for backup seal/release, keep full-duration barrier authoritative meanwhile | ADR 0010 exists with a ten-item required-protocol list including the specific "split after release but before upload completion" acceptance case 006 asked for. `backup-and-restore.md`'s honest full-duration-barrier language from the previous round is untouched. | **Confirmed, done well.** |
| Commission ADR 0011 for topology profiles, keep zone-only policy meanwhile | ADR 0011 exists; `08` now explicitly says it "does not authorize rack- or host-level RF=3 as a replacement production policy" until accepted. | **Confirmed, done well.** |
| Commission ADR 0012 for reconfiguration publication mapping | ADR 0012 exists with real required invariants (metadata intent never changes active quorum; directory never advertises early; at most one unfinalized transition per range); `02` and `03` both now link to it and correctly avoid asserting a bump-timing answer. | **Confirmed, done well.** |
| Reconcile ADR 0004 vs. document `05` through ADR 0013, not by silently rewriting the Accepted ADR | ADR 0004 gained a **Superseded in part by** header line pointing at ADR 0013 — the ADR body itself is untouched, consistent with the "do not rewrite an Accepted decision to hide history" convention. ADR 0013 explicitly supersedes only the unconditional physical placement and says RocksDB state-machine durability stays accepted. | **Confirmed, done correctly** — this is exactly the right way to amend history. |
| Commission ADR 0014 for bounded-staleness time model | ADR 0014 exists, correctly frames the two candidate models (local evidence age vs. actual value age/safe time) without picking one; `client-v1.proto`'s `StalenessBound` and `observed_age_ms` fields now carry "Proposed, not stable" comments. | **Confirmed, done well.** |
| Fold T1 (ReadIndex readiness), T2 (PreVote), T4 (peer-dispatch layering), and T6 (Exchange fairness) directly into existing documents rather than spinning up dedicated ADRs | T1 is now in `03` and ADR 0005 (current-term-commit precondition, explicit defer/`RETRY_LATER` behavior). T2 is ADR 0003's new evaluation gate 7. T4 is `09`'s new "Peer dispatch and fencing layers" section, matching the three-layer model 004/006 specified. T6 is in `internal-raft-v1.proto`'s `Exchange` comment and `09`/`12`'s admission-control prose. | **Confirmed, all four correctly folded inline rather than over-proliferating ADRs** — the right call, since none of them needed a product decision or a multi-way mechanism comparison the way A5/A6b/A8/T3/T5/N1 did. |
| Elevate O1 (bootstrap discovery/authentication) to a named P0 release-blocking ADR | `02`'s "Open decision — discovery and authentication" callout is **unchanged** — still plain prose, no ADR, no "release-blocking" language. | **Not yet done.** Flagged below as an outstanding item. |
| Define O2 (key/value/batch/scan limits) as a release-blocking resource contract | `01`'s "Open decision — key/value limits" callout is **unchanged**. | **Not yet done.** Flagged below as an outstanding item. |
| Preserve ADR 0007/0008's existing release-blocking boundaries without broadening them | Both ADRs are untouched apart from 0008 gaining the `Release impact` header (which 005 had flagged as a missing-but-wanted consistency fix, and which 006 didn't ask for again but is consistent with its spirit). | **Confirmed, and the standing loose end from review 005 — the missing `Release impact` field on ADR 0008 — is now resolved.** |

### Approval decisions

| # | Item | Approval | Note |
| --- | --- | --- | --- |
| A5 | Routing-epoch allocation → ADR 0009 | **Approved** | Executed correctly. New cross-reference gap found independently in Part B below (ADR 0009 and ADR 0012 don't reference each other despite deciding coupled questions). |
| A6b | Backup seal/release → ADR 0010 | **Approved** | Executed correctly. |
| A8 | Topology profiles → ADR 0011 | **Approved** | Executed correctly; remains a product decision, not a documentation one. |
| T3 | Reconfiguration publication → ADR 0012 | **Approved** | Executed correctly. |
| T4 | Peer-dispatch layering, inline | **Approved** | Executed correctly and matches the three-layer contract specified in 004/006. |
| T5 | Raft-log/I-O isolation → ADR 0013 + ADR 0004 reconciliation | **Approved** | Executed correctly, and the supersession was done the right way (header pointer, not a rewrite). |
| T6 | Exchange fairness, inline | **Approved** | Executed correctly. |
| N1 | Bounded-staleness time model → ADR 0014 | **Approved** | Executed correctly. Minor scope-boundary gap found independently in Part B below (whether ADR 0014 also governs `STALE`'s `observed_age_ms`, not only `BOUNDED_STALENESS`'s admission formula). |
| O1 | Elevate bootstrap discovery/authentication | **Approved (not yet executed)** | The recommendation is right and still stands; no ADR exists yet. Carried forward as an outstanding item. |
| O2 | Elevate key/value/batch/scan limits | **Approved (not yet executed)** | Same — right call, not yet built. Carried forward. |
| — | Preserve ADR 0007/0008 boundaries as-is | **Approved** | Confirmed unbroadened; ADR 0008 also picked up the `Release impact` header this round. |

Nothing in 006 is dismissed. Its restraint — six commissioning ADRs where a real product/mechanism decision was needed, four inline fixes where it wasn't, and no attempt to pre-select any of the open mechanisms — is exactly the discipline this review chain has been asking for since review 002, and it was carried through into the actual documents faithfully.

---

## Part B — Approval pass on the Proposed ADRs

Per your instruction, this section replaces another full design pass. `docs/adr/README.md` currently lists 14 ADRs; two (0002, 0004) are Accepted and out of scope here. The other 12 are Proposed. For each: **Approve** means I recommend moving it to Accepted as currently written; **not approved** means specific, concrete work remains before it should move, listed below it.

### Summary

| ADR | Decision | Recommendation |
| --- | --- | --- |
| 0001 — Module and deployment boundaries | Module/packaging architecture | **Approve**, with two non-blocking wording fixes |
| 0003 — Raft library selection | Adapter-isolated, gated library selection process | **Approve** |
| 0005 — Read consistency contract | Explicit consistency modes, ReadIndex not leases | **Approve** |
| 0006 — Transaction scope | Range-local atomicity only, explicit cross-range rejection | **Approve** |
| 0007 — Idempotency retention and GC | *(requirements record, no mechanism yet)* | **Not approved** — see feedback |
| 0008 — Authorization resource boundaries | *(requirements record, no mechanism yet)* | **Not approved** — see feedback |
| 0009 — Routing-epoch allocation | *(commissioning record, no mechanism yet)* | **Not approved** — see feedback |
| 0010 — Backup coordination and sealed snapshots | *(commissioning record, no mechanism yet)* | **Not approved** — see feedback |
| 0011 — Production topology profiles | *(commissioning record, no product decision yet)* | **Not approved** — see feedback |
| 0012 — Reconfiguration publication and fencing | *(commissioning record, no mapping yet)* | **Not approved** — see feedback |
| 0013 — Raft-log backend and I/O isolation | *(commissioning record, no mechanism yet — but its reconciliation clause is itself a real, immediately-effective decision)* | **Not approved** — see feedback |
| 0014 — Bounded-staleness time model | *(commissioning record, no model yet)* | **Not approved** — see feedback |

### Ready to accept

**ADR 0001 — Module and deployment boundaries: Approve.** This is the oldest, most-read ADR in the corpus and no review round across six passes has found a defect in the module boundaries themselves (client API / router / range replica / consensus adapter / storage engine / internal transport / administration plane). Every downstream document builds on this boundary set without contradiction, and its "Open implementation choices" correctly scope out exactly the things that should stay open (packaging specifics, auth mechanism, transport implementation, admission control) rather than things that should already be settled. Two small, non-blocking wording issues worth fixing on the next pass through this file (neither changes an invariant, so neither should hold up acceptance):

- "Range replica — owns... **lease/read policy**..." reads as if it presumes a leader-lease mechanism, which ADR 0005 explicitly defers in favor of ReadIndex. Rewording to "read-consistency policy" would remove the implication.
- "Range replica — owns... Raft lifecycle... and **split or merge** state transitions" lists merge as an owned responsibility, but merges are explicitly deferred/out of scope everywhere else in the corpus (`00`, `04`). Worth trimming to "split" alone, or explicitly marking merge as a future extension point.

**ADR 0003 — Raft library selection: Approve.** The direction being accepted is the adapter-isolation architecture and the gated-evaluation process, not a specific library — that's the same pattern already accepted in ADR 0002 (accepts an architecture with explicit open implementation choices, not every parameter). The PreVote evaluation gate added this round closes the one real gap prior reviews found (T2); CheckQuorum is correctly scoped as a separate, later decision rather than bundled in. No outstanding objection.

**ADR 0005 — Read consistency contract: Approve.** The four-mode consistency model, the mandatory explicit selection (no server-side default), the ReadIndex-not-leases decision, and the response-metadata requirements have all been independently reviewed multiple times without a surviving objection, and the T1 current-term-commit precondition is now correctly folded in as part of the `LINEARIZABLE` contract rather than left implicit. Accepting this ADR does not require `BOUNDED_STALENESS` to be fully specified — the ADR already correctly names ADR 0014 as the owner of that remaining piece, the same way ADR 0004 carries its own explicitly open items while Accepted.

**ADR 0006 — Transaction scope: Approve.** Small, clean, and untouched by any finding across six review rounds: range-local atomicity, an explicit `CROSS_RANGE_UNSUPPORTED` rejection instead of partial execution, and a comprehensive, honest list of what a future cross-range transaction ADR would need to cover. Nothing to add.

### Not yet ready — commissioning records, not decisions

The remaining eight ADRs share a structural property worth naming explicitly, because it's the actual reason none of them should move to Accepted yet: **each one says, in its own text, that it does not select a mechanism.** ADR 0007: "No specific time window, sequence scheme, session model, error token, or client workflow is selected by this proposed ADR." ADR 0009: "This proposed ADR does not select between them." ADR 0010: "This proposed ADR commissions that work. It does not release the barrier early or adopt the... sketch as final behavior." ADR 0011, 0012, 0013, 0014 all contain an equivalent sentence. That's the right way to write a commissioning record, and it's exactly what 002 through 006 asked for at each step — but it also means none of them yet contains the thing "Accepted" is supposed to mean ("the project has committed to the direction"). There is no direction here yet, only a well-specified problem statement, a required-invariants list, and an evidence bar a future direction must clear. Marking any of these Accepted today would be a documentation-status win that doesn't correspond to a real decision underneath it — precisely the failure mode this entire review chain has been built to catch.

One structural risk worth flagging once, since it applies to all eight: **ADR 0007's "Consequences while proposed" section says "Distributed mutation implementation and production-readiness claims remain blocked" as a consequence *of being proposed*.** Read literally, that implies the block lifts once the ADR is *merely accepted* — but accepting only the requirements list (without a chosen, evidenced mechanism) would not actually give Stoneforge a working idempotency contract. The same ambiguity exists in ADR 0008's equivalent sentence. **Recommendation: before either ADR moves to Accepted, add one sentence clarifying that acceptance of the required-invariants scope is a necessary but not sufficient condition — the release block lifts only once a specific mechanism satisfying those invariants is itself accepted (whether as an amendment to the same ADR or a superseding one).** This is cheap to fix and prevents a future "we accepted the ADR, so we're unblocked" misreading.

Per-ADR feedback beyond that shared point:

**ADR 0007 — Idempotency retention and GC.** Strong as a requirements record — nine required contract elements, five hard invariants, explicit evaluation criteria comparing at least three mechanism classes, and a substantial P0 test list. One cross-ADR gap not addressed by either 0007 or 0008: **what happens when a client's authorization is revoked between an original mutation and a retry of the same idempotency key?** Should the replayed result still be honored (since it was valid when it committed), or does a revoked principal's retry get rejected even though it's not creating a new mutation? Neither ADR states this, and it's a real interaction between the two decisions this round produced. Recommend adding it to either ADR's required-invariants list before both are finalized.

**ADR 0008 — Authorization resource boundaries.** Comprehensive: the namespace/span-vs-range-assignment split is well-reasoned and its required invariants correctly prevent the specific failure modes reviews 002/003 raised (split/move widening or narrowing a grant, peer traffic outside current assignment). The idempotency-interaction gap above applies here too. No other substantive gap found.

**ADR 0009 — Routing-epoch allocation.** Well-scoped against the concern that produced it. **Gap: ADR 0009 and ADR 0012 decide coupled questions without referencing each other.** ADR 0012 will determine which membership-change events cause a generation/epoch bump; that answer directly determines how *often* ADR 0009's allocator needs to run and under what concurrency, which matters for evaluating its scalability. Recommend cross-referencing the two ADRs and resolving them as a pair, or at least sequencing 0012 before finalizing 0009's evaluation.

**ADR 0010 — Backup coordination and sealed snapshots.** The ten-item required-protocol list is thorough and includes the specific hard case (split after barrier release, before upload completion) that makes this genuinely difficult. Minor gap: concurrent-backup-operation behavior (can a second `CreateBackup` run while one is in flight, or must it queue) isn't addressed; likely a reasonable V1 simplification to serialize, but worth stating rather than leaving implicit.

**ADR 0011 — Production topology profiles.** Well-framed as a product decision, correctly refuses to pre-select a profile, and item 8 already anticipates the "explicit reduced-redundancy mode" option rather than forcing a binary supported/unsupported choice. This is a business/product call outside a documentation review's authority to make; nothing further to add from a design-review perspective.

**ADR 0012 — Reconfiguration publication and fencing.** The required invariants are the strongest part of this ADR (metadata intent never overrides committed quorum; no early advertisement; at most one unfinalized transition per range) and are worth treating as settled even before the exact mapping is chosen. See the ADR 0009 cross-reference gap above — the main outstanding issue.

**ADR 0013 — Raft-log backend and I/O isolation.** The reconciliation clause is done exactly right — it doesn't quietly rewrite ADR 0004, and it correctly narrows what's actually still open (physical placement/backend) from what's settled (RocksDB as the state-machine engine, the atomic-apply boundary). One addition worth making to its required-evidence list: since T1's read-readiness gate depends on how quickly a new leader can commit a current-term entry, and storage stalls could lengthen that window, the eventual benchmark should also measure **time-to-read-readiness under storage pressure**, not only append-acknowledgement/heartbeat/election latency.

**ADR 0014 — Bounded-staleness time model.** Honest framing of the two candidate models and their tradeoffs. One scope-boundary question worth resolving explicitly: `observed_age_ms` is a field on the shared `ResponseHeader`, returned by **both** `BOUNDED_STALENESS` and `STALE` reads (per `01`'s consistency table, `STALE` already returns "observed age"). ADR 0014's title and context frame it as the *bounded-staleness* time model specifically. **Recommend the ADR explicitly state whether its accepted time model also defines `observed_age_ms`'s meaning for `STALE` reads, or whether `STALE`'s reported age stays a separate, informal, best-effort value** — as written, it's ambiguous whether accepting this ADR settles that too.

### Outstanding, not yet drafted

Two items 006 correctly called for remain unbuilt:

- **O1 — Bootstrap discovery and authentication.** `02`'s callout ("without that, a client cannot safely distinguish a helpful redirect from a topology spoof") is still a plain "Open decision," not a named, release-blocking ADR. Given its severity (it's a pre-authentication trust/spoofing boundary, arguably more foundational than several of the six ADRs created this round), this should be the next one drafted.
- **O2 — Key/value/batch/scan limits.** Still a plain "Open decision" in `01`. Lower urgency than O1 but still correctly flagged as release-blocking before distributed writes, since these limits gate Raft entry sizing and interact directly with ADR 0003's evaluation gates and ADR 0013's I/O-isolation work.

---

## Assessment 006 score

**8.9 / 10** — matching or slightly exceeding 004's calibration, with a fully clean execution trace: every recommendation it made was checked against what actually got built, and every check passed except the two items (O1, O2) it correctly flagged as *not yet done* rather than claiming were done.

| Dimension | Score | Basis |
| --- | --- | --- |
| Factual accuracy | 9.5 / 10 | Every verifiable claim about ADR 0004's supersession mechanics, the required-invariant framing, and the mechanism/requirement distinction checked out. |
| Calibration | 9 / 10 | Correctly distinguishes "commission an ADR" (approvable now) from "accept a mechanism" (not yet) across all eight items — no premature commitments anywhere in the disposition table. |
| Completeness | 8.5 / 10 | Caught real remaining gaps (O1, O2) that no prior round had explicitly elevated to release-blocker status; didn't surface the ADR 0009/0012 coupling or the ADR 0007/0008 idempotency-vs-revocation interaction found independently in this round, but those are genuinely new findings rather than things 006 should be faulted for missing. |
| Actionability | 9 / 10 | The staged decision queue and approval boundary are, once again, concrete and correctly sequenced, and this round's diff shows they were followed almost exactly. |

As requested, this document does not re-score the design as a whole — the design review portion of this cycle is intentionally the ADR-by-ADR pass above rather than another end-to-end pass.
