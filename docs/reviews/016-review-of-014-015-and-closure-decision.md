# Review of assessments 014 and 015, and the closure decision

> **Status:** review, for approval alongside 001–015. This document does not change ADR or documentation status by itself.

- **Documents reviewed:** [014 — assessment of review 013 and the ADR closure program](014-assessment-of-review-013-and-adr-closure-program.md), [015 — Proposed ADR acceptance program](015-proposed-adr-acceptance-program.md)
- **Date:** 2026-08-31
- **Purpose:** verify 014 and 015 against the current design; give the requested approve/not-approved treatment; and directly resolve the tension between "approve the remaining ADRs" and what the design itself currently supports.

## The direct answer first

**None of ADRs 0007–0016 can be marked Accepted right now, and 014/015 — the documents I was asked to approve — are the ones saying so, correctly.** I re-verified this independently rather than taking their word for it: every one of the ten still contains an explicit "this proposed ADR does not select..." sentence, and none has a chosen mechanism anywhere in the design. Marking them Accepted today would not be "closing the loop" — it would be recording a decision that was never made, which is the exact failure mode this entire nine-round review chain exists to prevent (see round 004's finding on ADR 0007/0008's status wording, and every round since).

What genuinely **is** ready to close: the review-only refinement cycle. Rounds 1 through 13 converged — the last five assessment rounds (008, 010, 012, 013, 014) produced zero factual corrections between them. That phase of work is done, and I can say so plainly. What's left is a different kind of work — actually selecting mechanisms and product profiles, which needs named decision owners (a security owner, a product owner, an implementer) that a documentation review can't supply on its own. 015 already says this explicitly and builds the right structure for it. Below is the review you asked for, plus a concrete next step if you want real ADR acceptances rather than just a closed review thread.

## Review of 014

### Verdict: Approve.

014's reasoning is sound and everything it claims checks out:

| Claim | Verification | Result |
| --- | --- | --- |
| Review 013's five approvals need no further correction | I wrote review 013; re-confirmed its five items are still accurately reflected in the current files (ADR 0015→0014 conditional link, `09`/`12`→0016 links, unchanged ADR status, the 008/010 lookback). | **Confirmed.** |
| No ADR becomes Accepted "because each lacks... one selected implementable mechanism" | Grepped all ten remaining Proposed ADRs: every one still contains explicit non-selection language. | **Confirmed.** |
| The review chain has converged (four consecutive assessments with no correction) | True through round 013; this round (016) makes it five knowing 014 needed none either. | **Confirmed, and still holding.** |
| The two-gate model (decision-complete vs. acceptance-evidence) is the right next structure | Sound distinction — separates "we picked a direction" from "we proved it works," which is exactly the gap every prior round kept finding informally. Formalizing it is a real improvement. | **Agree.** |

### Approval decisions

| # | Item | Approval | Note |
| --- | --- | --- | --- |
| 1 | Review 013 confirmed closed | **Approved** | |
| 2 | No-ADR-status-change conclusion | **Approved** | This is the load-bearing conclusion of the whole document and it's correct. |
| 3 | Two-gate model introduced | **Approved** | Formalized in 015; reviewed below. |
| 4 | Dependency-bundle ordering (8 bundles) | **Approved** | Matches 015's program tracker exactly. |

Nothing dismissed.

## Review of 015

### Verdict: Approve the program structure. Two concrete refinements requested before it's used as the operating process.

015 is a well-built piece of process design — the decision-package template (14 sections), the evidence-state vocabulary (`planned`/`implemented`/`passing`/`quarantined`/`not-applicable`, consistent with the `quarantined` definition already established in `testing/correctness-matrix.md`), and the dependency graph are all sound and internally consistent with everything found across rounds 7–13. The program tracker's bundle assignments match the coupling findings from those rounds exactly (0009/0012, 0007/0008, 0007/0016), and it correctly surfaces one coupling no prior round named explicitly: **ADR 0016's accepted admission/scheduler assumptions are an input to ADR 0013's I/O-isolation evidence**, since both eventually touch queueing and backpressure on the same shared path. That's a legitimate, useful addition.

Two gaps worth closing before treating this as the live process:

1. **Gate A doesn't require independence.** Gate B explicitly requires "an independent evidence assessment" and "an independent review" before acceptance. Gate A only says "a substantive design review may approve the selected direction" — it doesn't say that review has to be independent of the package's author. Given how much this whole chain has relied on independent re-verification catching real gaps (round after round), the same requirement should apply at Gate A: whoever selects the mechanism should not be the sole approver of that selection.
2. **No aggregation rule from scenario-level evidence to ADR-level Gate B eligibility.** The evidence-state table is per-scenario; the program tracker's "Gate-B evidence class" column is per-ADR. Nothing states the rule connecting them. Recommend adding one sentence: an ADR reaches Gate B only when every required P0 scenario across every listed evidence class for that ADR is `passing` or an approved `not-applicable` — otherwise a handful of passing scenarios next to one quietly-`planned` one could look like readiness.

### Approval decisions

| # | Item | Approval | Note |
| --- | --- | --- | --- |
| 1 | Two-gate lifecycle (decision-complete / acceptance-evidence) | **Approved** | |
| 2 | Evidence-state vocabulary | **Approved** | |
| 3 | Decision-package template | **Approved** | |
| 4 | Program tracker and bundle assignments | **Approved** | Including the new 0016→0013 coupling. |
| 5 | Dependency graph | **Approved** | |
| 6 | Gate A independence requirement | **Not yet — add it** | Concrete, one-sentence fix, see above. |
| 7 | Scenario-to-ADR evidence aggregation rule | **Not yet — add it** | Concrete, one-sentence fix, see above. |
| 8 | Status-synchronization rule | **Approved** | |
| 9 | "First executable queue" (A1 / ADR 0015 next) | **Approved** | Correct next target — it's the top of the dependency graph and blocks client/node trust for everything downstream of it. |

## What "closing the loop" actually looks like from here

Two honest options, not one forced one:

1. **Declare the review-refinement phase closed now.** That's real and defensible: the design corpus went from a first-pass draft with real structural and protocol gaps (round 001) to a fully cross-referenced, invariant-traced, dependency-mapped set of commissioning ADRs with a formal acceptance process (round 015), verified clean across five straight rounds. That arc is complete. I can say the review chain is done without saying the ADRs are Accepted — those are different, both-true claims.
2. **If you want actual ADR acceptances, not just a closed review thread**, the honest path is the one 015 already lays out: run Gate A on ADR 0015 first (bootstrap authority — it's the top of the dependency graph and gates everything else). That requires picking an actual trust-anchor mechanism, which needs a named security/operations owner, not just another documentation pass. I can draft a first-cut decision package for it right now if you want a concrete starting point — genuinely selecting a direction (not just restating ADR 0015's requirement list), with alternatives compared and one recommendation made — for your security/product owner to review and approve. That would be real progress toward Accepted status rather than another round of confirming the requirements are well-written.

Tell me if you want #2, and I'll start on the ADR 0015 decision package.
