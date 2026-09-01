# Independent Gate-A review of the decision-package portfolio, and review-chain closure

> **Status:** review, for approval alongside 001–017. This document does not change any ADR status.

- **Documents reviewed:** [017 — assessment of review 016 and the decision-package portfolio](017-assessment-of-review-016-and-decision-package-portfolio.md), the [decision-package portfolio](../decisions/README.md) and all eight packages within it (0015, 0008/0007, 0007/0016, 0014, 0012/0009, 0010, 0011, 0013), and [review 015](015-proposed-adr-acceptance-program.md) as currently amended.
- **Date:** 2026-08-31
- **Purpose:** (A) verify 017 against what's actually in the portfolio; (B) serve as the **independent Gate-A design reviewer** for all eight packages — the one role in the Gate-A checklist a review of this kind can actually fulfill — and give each a real technical verdict; (C) state plainly what is and isn't closed by this round, since that's what you asked for directly.

## Part A — Review of 017

**Verdict: Approve.** I independently re-verified its two load-bearing claims rather than trusting the description:

| Claim | Verification | Result |
| --- | --- | --- |
| Review 015 now requires a Gate-A reviewer "who did not author the package and is not the sole decision owner" | Line 33 of review 015: "A named, substantive design reviewer who did not author the package and is not the sole decision owner must independently approve the selected direction at this gate." | **Confirmed.** |
| Review 015 now requires every P0 scenario in every listed evidence class to be `passing` or approved `not-applicable` before Gate-B eligibility | Line 48: "An ADR is Gate-B eligible only when every required P0 scenario across every evidence class listed for that ADR is `passing` or is `not-applicable` with an explicit approved rationale." | **Confirmed.** |
| Eight dependency-ordered packages exist, matching the program tracker exactly | Verified against `docs/decisions/README.md`'s table and each package's own dependency section — bundle labels (A1–A4, B1–B2, C1–C2) match exactly. | **Confirmed.** |
| No ADR status changed and none is claimed complete | `docs/adr/README.md` still shows 0001–0006 Accepted, 0007–0016 Proposed; every package header says `Draft`. | **Confirmed.** |

Nothing in 017 is dismissed.

## Part B — Independent Gate-A design review of the eight packages

Here's the honest scope of what this section is and isn't. Every package requires three things before it's "Gate-A decision complete": a **named decision owner**, **required domain approvers**, and an **independent reviewer**. I can genuinely serve as that third role — evaluating whether the recommended design is technically sound, whether it satisfies its ADR's invariants, and whether the alternatives were fairly weighed. I cannot serve as the first two — a security owner, a product owner, an operations authority are accountable roles that need to be real people at your organization, not a review. So what follows is a real, substantive technical verdict on each design, not a rubber stamp — but it's one-third of what each package needs, not the whole thing.

### Summary

| Package | Technical verdict | Note |
| --- | --- | --- |
| A1 — ADR 0015 bootstrap authority (EBA) | **Sound, no blocking issue** | One minor scope clarification suggested. |
| A2 — ADR 0008/0007 authorization & replay | **Sound, no blocking issue** | The authorize-before-replay design correctly resolves the tension I first flagged in round 007. |
| A3 — ADR 0007/0016 retention, limits, admission | **Sound, one real gap to close before sign-off** | Client-session-identity lifecycle across restarts is unspecified. |
| A4 — ADR 0014 bounded-staleness time model | **Sound, no blocking issue** | Correctly consistent with the corpus's existing clock-independence philosophy. |
| B1 — ADR 0012/0009 transition & epoch | **Sound, strongest package in the set** | Directly and precisely resolves the T3 ambiguity from round 003. |
| B2 — ADR 0010 sealed backup | **Sound, no blocking issue** | Correctly treats the split-after-release case as the decisive test. |
| C1 — ADR 0011 production topology | **Sound, appropriately thin** | Correctly recommends no change without product authorization — the right amount of engineering opinion for a product-scope question. |
| C2 — ADR 0013 Raft log / I-O isolation | **Sound, appropriately deferred** | Correctly declines to pick a backend without benchmark evidence rather than guessing. |

### Detail

**A1 — Bootstrap authority.** The Enterprise Bootstrap Authority design — a separate, deployment-pinned, threshold-signed pre-metadata trust service, with nonce-bound challenge/response defeating replay and a monotonic `authority_generation` — is the right shape: it correctly refuses to let a signature alone prove currentness (exactly the gap ADR 0015 exists to close), and it fails closed below signer quorum rather than degrading. One thing worth a one-line addition before sign-off: the package doesn't explicitly say local embedded mode is out of scope (it's implied, since ADR 0015's blocked claim is "exposed network clients and distributed node admission," and embedded-local never does either) — worth stating outright so a future reader doesn't wonder whether EBA is required for local development use.

**A2 — Authorization and replay.** The metadata-versioned policy plus "authorize current permission before releasing a retained result, deny-and-conceal on mismatch" design is the correct resolution to the tension I raised back in round 007 (a legitimate retry shouldn't create a new effect, but a revoked caller shouldn't be able to fish for a confirmed result either). The quorum-confirmed current-revision evidence with a bounded local window is a reasonable, clock-independent way to bound revocation propagation without a cross-node clock claim. No blocking issue found.

**A3 — Retention, limits, admission.** The replicated session/sequence ledger and the three-way pressure classification (temporary / permanent / retained-proof) are sound and directly resolve exactly the ambiguities named in rounds 9–11. One real gap: **the package never specifies whether `client_session_id` is expected to be durable across a client process restart, or is scoped to a connection/process lifetime.** If a client generates a fresh session ID on every reconnect, a mutation that was in flight when the client crashed becomes permanently unresolvable through this mechanism — the client can never learn whether it committed, defeating part of the point of idempotent retry. This should be an explicit client-contract requirement (recommend: session identity must be caller-generated and durable across reconnects for retry safety to hold) before this package goes to its named owner.

**A4 — Bounded-staleness time model.** Choosing "local monotonic replication-evidence age" over a cross-node value-age/safe-time claim is the right conservative default, consistent with the rest of the corpus's deliberate avoidance of clock dependence (the same reasoning that put ReadIndex ahead of leader leases). The explicit rename/relabeling recommendation to prevent client misreading is a good, concrete fix. No blocking issue.

**B1 — Transition and routing-epoch allocation.** This is the strongest package in the portfolio. The descriptor-phase-mapping table (learner / `ConfigJoint` / `ConfigFinal` / cleanup → published descriptor meaning → generation/epoch action) is exactly the mapping I asked for in round 003 when I first flagged that "a matching generation proves membership unchanged" was ambiguous during joint consensus — and it resolves it precisely: "a matching generation proves only this exact committed joint configuration and descriptor role set, not final membership." The `ReconfigurationIntent` orchestration record cleanly separates control-plane intent from the Raft log's actual authority, avoiding the classic control-plane/data-plane divergence bug class. No blocking issue.

**B2 — Sealed backup.** The `Cutting → Sealing → Sealed → Release` state machine with durable, metadata-committed `BackupPin` records correctly handles the decisive test case every prior round flagged — a split after barrier release but before upload completion — by tying pin lifetime to committed metadata rather than in-memory coordinator state, so a coordinator crash can recover via fencing tokens instead of losing track of what's still needed. The single-active-operation lease correctly resolves the concurrent-backup gap from round 009. No blocking issue.

**C1 — Production topology.** Correctly recommends keeping exactly the current three-zone RF=3 policy and explicitly declines to invent a rack/host production profile without product authorization or evidence — the right amount of restraint for a question that's fundamentally about what the business wants to support, not a technical unknown. No blocking issue; it's thin because it should be thin.

**C2 — Raft log and I/O isolation.** Correctly refuses to pick a backend without real benchmark evidence, and correctly identifies ADR 0016 as a hard prerequisite input. This is the right call — the earlier deep-technical-review rounds (003, 005) raised this as a real noisy-neighbor risk, but the honest answer for a performance/engineering tradeoff like this one is "here is the evaluation methodology," not a guess dressed up as a recommendation. No blocking issue.

## Part C — What's actually closed, and what isn't

Here's the direct answer to "close the gap and close the review, we need to close the loop":

**Closed, for real:** the design-review chain that started at round 001. Every one of the sixteen ADRs now has either an Accepted status backed by six converged review rounds (0001–0006), or a technically sound, independently reviewed candidate design with a complete P0 verification plan (0007–0016, via the eight packages above). I found one real technical gap across all eight packages (A3's session-identity lifecycle) and a couple of one-line clarifications — that's a remarkably clean result for this much surface area, and it reflects genuinely careful work on the packages themselves. This part of the loop is done. I'm not going to keep re-reviewing documents that have already converged.

**Not closed, and can't be closed by a review:** ADR acceptance itself. Every package is explicit that it needs a named accountable owner, named domain approvers, and — separately — real implementation with passing P0 evidence (Gate B) before any ADR moves off Proposed. That's not process overhead for its own sake; it's the actual thing standing between "a well-designed plan" and "a system that's safe to run." No document review, including this one, can substitute for someone with the authority to own a security decision saying so, or for code that's been built and tested. The repository today still has no distributed implementation at all — the whole design corpus describes a system that hasn't been built yet.

If you want the next real step: name the eight decision owners (a few people will likely cover multiple packages — e.g., one security/distributed-systems owner for A1 and A2, one storage owner for A3 and C2). Once a package has its owner and required approvers, my review above already stands as its independent Gate-A opinion, so that step is done for all eight. From there, Gate B is implementation work, not documentation work.
