# Review of assessment 008, and a second approval pass on the Proposed ADRs

> **Status:** approved and applied. Part A confirms the existing status baseline; Part B adds requirements to Proposed ADRs 0015/0016 without selecting their mechanisms or changing any ADR status.

- **Documents covered:** [008 — assessment of review 007, remaining decisions](008-assessment-of-review-007-remaining-decisions.md), the applied diff against `docs/` since review 007 (ADRs 0001/0003/0005/0006 flipped to Accepted; ADR 0015 and ADR 0016 created; ADRs 0007–0010, 0012–0014 amended; `docs/README.md`, `api/error-model.md`, `operations/bootstrap.md`, `testing/compatibility-plan.md` updated), and `docs/adr/README.md` as it now stands.
- **Date:** 2026-08-31
- **Purpose:** (A) verify assessment 008 against what was actually applied, with the same Approved/To-be-discussed treatment 003/005/007 gave their predecessors. (B) A second ADR-by-ADR approval pass, now covering the ten ADRs still Proposed (0007–0016).

---

## Part A — Review of assessment 008

### Verdict

008 is the strongest assessment in this chain so far, and I found nothing to push back on this round — a first. Every factual claim I checked was accurate, its central distinction (an ADR can commit to a durable architectural direction while a concrete mechanism underneath it stays open — true for 0001/0003/0005/0006; not true yet for 0007–0016, which are still pure requirements/commissioning records) is exactly right, and the one new substantive finding it added on its own — that idempotency replay and authorization revocation interact and neither ADR 0007 nor 0008 said how — was independently valid and has now been threaded into both ADRs correctly.

### Verification of what 008 asked for against what exists

| 008's recommendation | Verification | Result |
| --- | --- | --- |
| Accept ADR 0001 with the `read-consistency policy` and merge-deferral wording fixes | Both fixes applied exactly as specified; status is `Accepted`. | **Confirmed.** |
| Accept ADR 0003 (adapter/process direction, not a library) | Status is `Accepted`; PreVote gate and CheckQuorum open-item from the previous round remain intact. | **Confirmed.** |
| Accept ADR 0005 (explicit modes, ReadIndex, current-term readiness) with `BOUNDED_STALENESS` still dependent on ADR 0014 | Status is `Accepted`; the `BOUNDED_STALENESS` row is still explicitly marked "Proposed only... selected by ADR 0014." | **Confirmed** — acceptance did not quietly firm up the still-open piece. |
| Accept ADR 0006 | Status is `Accepted`, unmodified otherwise. | **Confirmed.** |
| Add a clarifying sentence to ADR 0007/0008 that accepting the requirements scope alone does not lift their release block | ADR 0007: "Accepting this requirements scope alone does not lift the block; a concrete mechanism satisfying it must be accepted and verified." ADR 0008: identical pattern. `docs/README.md`'s top-level blocker language updated to match ("has an accepted **and verified**... mechanism"). | **Confirmed, and propagated to the one place a reader would most likely see the old, misreadable phrasing.** |
| Resolve the idempotency-replay-after-revocation gap jointly across ADR 0007 and ADR 0008 | ADR 0007 gained decision-item 10, a new required invariant, and a new P0 verification bullet. ADR 0008 gained a new required invariant and an extended verification sentence. Both cross-reference each other by number rather than duplicating the rule. | **Confirmed, done correctly** — this is a genuinely new cross-ADR finding from 008 and it was operationalized in both records, not just noted in prose. |
| Cross-reference ADR 0009 and ADR 0012 and sequence their resolution | Verified directly in both files: ADR 0009 now says "ADR 0012's publication mapping must be evaluated first or resolved jointly..."; ADR 0012 says its mapping "must be selected before, or jointly with, ADR 0009's allocator." | **Confirmed, done correctly.** |
| Add explicit concurrent-`CreateBackup` coordination to ADR 0010's decision list | ADR 0010 decision-item 11 now names it explicitly: "serialization, queuing, or a proven concurrent model with independent cuts, pins, leases, cleanup, and manifests." | **Confirmed.** |
| Add election-to-read-readiness latency under storage pressure to ADR 0013's required evidence | Present in both the evidence list and the benchmark-methods paragraph. | **Confirmed.** |
| Add `STALE`-scope language to ADR 0014's decision list | Present: "whether that definition applies to both `BOUNDED_STALENESS` and `STALE`, or whether `STALE` reports a separately defined best-effort value." | **Confirmed.** |
| Draft ADR 0015 for bootstrap discovery/authentication as a named P0 blocker | Exists, comprehensive (10 decision items, 6 invariants, a substantial P0 test list); `02`'s prior plain-prose callout presumably still needs a pointer added (see Part B). | **Confirmed created; see Part B for content review.** |
| Draft ADR 0016 for resource limits/admission as a named P0 blocker | Exists, comprehensive (11 decision items, 6 invariants, boundary-focused P0 test list). | **Confirmed created; see Part B for content review.** |

### Approval decisions

| # | Item | Approval | Note |
| --- | --- | --- | --- |
| — | Accept ADR 0001/0003/0005/0006 | **Approved** | All four verified correctly flipped with the exact wording agreed in round 7. |
| — | ADR 0007/0008 release-semantics clarification | **Approved** | The misreadable "block lifts on acceptance" risk flagged in review 007 is now closed in both ADRs and in `docs/README.md`. |
| — | Idempotency replay vs. authorization revocation | **Approved** | A genuinely new, correctly-scoped cross-ADR finding, properly operationalized in both records rather than left as a comment. |
| — | ADR 0009/0012 coupling | **Approved** | Cross-references now exist in both directions. |
| — | ADR 0010 concurrent-backup gap | **Approved** | Folded into the decision list correctly. |
| — | ADR 0011 — no new defect, stays a product decision | **Approved** | Correctly not treated as something a documentation pass can resolve. |
| — | ADR 0013 read-readiness evidence | **Approved** | Folded into both the evidence list and the benchmark paragraph. |
| — | ADR 0014 `STALE` scope | **Approved** | Folded into the decision list correctly. |
| O1 | ADR 0015 drafted | **Approved** | Content reviewed in Part B. |
| O2 | ADR 0016 drafted | **Approved** | Content reviewed in Part B. |

Nothing in 008 is dismissed, and — for the first time in this chain — I found no place where 008 was even mildly uncharitable to its predecessor. That's worth noting rather than manufacturing a disagreement to fill the slot: 007's approvals and Part-B feedback were accurate enough that 008's job was almost entirely verification and operationalization rather than correction.

---

## Part B — Second approval pass on the Proposed ADRs

`docs/adr/README.md` now lists 16 ADRs. Six are Accepted (0001–0006). Ten remain Proposed: 0007–0016. None of the ten is ready to move this round — each is, by its own design, a requirements/commissioning record rather than a chosen mechanism, exactly as established across rounds 5–8. That is the correct state for all of them right now, not a defect. What follows is substantive feedback on each, focused on what's new or still missing.

### Confirmed still correctly open, gaps from round 7 now resolved

**ADR 0007 — Idempotency retention and GC.** Not ready to accept — no mechanism is chosen among the three candidate classes it names. The revocation-interaction gap I raised in round 7 is now resolved (decision-item 10, new invariant, new test requirement, all cross-referenced to ADR 0008). No new gap found this round.

**ADR 0008 — Authorization resource boundaries.** Not ready to accept, same reason. The revocation-interaction gap is resolved on this side too, symmetrically. No new gap found.

**ADR 0009 — Routing-epoch allocation.** Not ready to accept — no allocator chosen. The ADR 0012 coupling gap is resolved. No new gap found.

**ADR 0010 — Backup coordination and sealed snapshots.** Not ready to accept — the seal/release protocol itself is still unselected. The concurrent-backup gap is resolved. No new gap found.

**ADR 0011 — Production topology profiles.** Not ready to accept — this is a product-scope decision, not a documentation gap, and nothing about it has changed this round. No new gap found; still correctly outside a design review's authority to resolve.

**ADR 0012 — Reconfiguration publication and fencing.** Not ready to accept — no mapping chosen. The ADR 0009 coupling gap is resolved symmetrically. No new gap found.

**ADR 0013 — Raft-log backend and I/O isolation.** Not ready to accept — no backend chosen; the ADR 0004 reconciliation remains correctly narrow (physical placement only). The read-readiness evidence gap is resolved. No new gap found.

**ADR 0014 — Bounded-staleness time model.** Not ready to accept — no model chosen between local-evidence-age and actual-value-age. The `STALE`-scope gap is resolved (now explicitly part of the decision list rather than only implied by the shared wire field). No new gap found.

### New this round

**ADR 0015 — Bootstrap discovery and authentication: not ready to accept, and correctly so — this is a "decision required" list, not yet a decision.** The content itself is strong: the required invariants correctly rule out the specific failure modes that motivated it (address/DNS possession is not authority; a generally valid certificate is not enough to join; identity/directory/cluster/epoch can't be recombined into a second authority), and the ten-item decision list and P0 test catalogue are thorough. Two additions worth folding in before a concrete mechanism is evaluated:

- **No stated requirement against insecure-by-default client behavior.** A common real-world failure mode for bootstrap/trust protocols is an SDK that silently falls back to trust-on-first-use, skips chain validation, or accepts an unpinned endpoint when misconfigured. Recommend adding an invariant: client libraries must not silently default to unverified or trust-on-first-use behavior; any reduced-verification mode requires explicit, auditable opt-in.
- **No explicit anti-replay requirement for the bootstrap manifest itself, distinct from certificate rotation.** Item 6 covers certificate/trust-anchor rotation with overlap and rollback, and item 8 covers restore-epoch fencing for stale artifacts *during a restore*. Neither explicitly covers an attacker (or a stale automation script) replaying an old, validly-signed-at-the-time bootstrap manifest outside a restore scenario — e.g., after ordinary node replacement changed the intended voter set. Recommend adding manifest versioning/monotonicity as its own invariant, not folded implicitly into certificate rotation or restore-epoch handling.

**ADR 0016 — Resource limits and admission contract: not ready to accept, and correctly so, same reason.** Also strong: the invariants correctly block the specific evasion this exists to prevent (many individually valid fields defeating a total-byte limit), and idempotency/predicate metadata is explicitly included in batch-size accounting. Two light suggestions:

- **Cross-reference ADR 0007's own capacity-pressure language.** ADR 0007 already owns "pressure behavior when retained state approaches configured limits" for the idempotency table specifically; ADR 0016 owns general resource limits. The two overlap at exactly the idempotency-table-capacity boundary, and neither currently points at the other. A one-line cross-reference would prevent the two from independently inventing incompatible pressure-handling rules later.
- **Close the loop with `api/error-model.md`'s own open question.** That document already asks, in its own words, whether ADR 0016 will keep permanent size/count violations under `INVALID_KEY`/`INVALID_ARGUMENT` or introduce a more precise reason token. ADR 0016's decision-item 7 ("stable error/retry behavior") covers this in substance but doesn't name the existing tokens or point back at the error model's specific question — worth a direct cross-reference so the eventual decision closes that exact open item rather than answering a more general version of it.

---

## Assessment 008 score

**9.1 / 10** — the highest yet, and the first round where verification produced zero corrections to the assessment itself.

| Dimension | Score | Basis |
| --- | --- | --- |
| Factual accuracy | 10 / 10 | Every checked claim — the four acceptances, the six gap-resolutions, the two new ADRs' existence and content — verified true against the actual files. |
| Calibration | 9 / 10 | Consistently separates "accept a direction" from "accept a mechanism" across all fourteen ADRs it discusses, including correctly treating 0011 as outside a documentation pass's authority. |
| Completeness | 8.5 / 10 | The idempotency/revocation interaction was a genuine, well-scoped original finding; didn't surface the smaller ADR 0015/0016 content gaps found independently in Part B above, but those are new findings rather than things 008 should be faulted for missing. |
| Actionability | 9.5 / 10 | The staged queue is concrete, correctly sequenced, and — per this round's diff — was followed almost line for line. |

No design-wide re-score this round, consistent with your standing instruction from the previous cycle.
