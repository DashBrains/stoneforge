# Review of assessment 012

> **Status:** approved and applied. This review confirms assessment 012 and its already-applied ownership links; it requires no further design correction and changes no ADR status.

- **Document
  assessed:** [012 — assessment of review 011, applied cross-references](012-assessment-of-review-011-applied-cross-references.md)
- **Date:** 2026-08-31
- **Scope:** 012's verification of review 011, its lookback over assessments 008 and 010, and the three applied
  cross-references (ADR 0015→ADR 0014, `09`→ADR 0016, `12`→ADR 0016)
- **Method:** independently re-read every file 012 makes a claim about, rather than trusting its description of them;
  separately checked one adjacent area (`performance-methodology.md`, `client-v1.proto`, and a broader grep for unowned
  size/limit language) that 012 didn't claim to cover, to see whether its scope missed anything.

## Verdict

012 is accurate. Every specific claim it makes checks out against the current files, its self-imposed scope discipline
(mechanism-neutral cross-references only, no ADR status change, no numerical or protocol selection) is followed exactly
in the applied diff, and its "lookback" over its own two predecessor assessments (008, 010) is itself correct — I
independently re-verified 008 and 010 in rounds 009 and 011 and reached the same conclusion 012 reaches here. I also
checked one thing outside 012's stated scope (whether other size/limit-bearing documents were missing the same kind of
ADR 0016 ownership link that `09` and `12` were missing) and found the gap already closed elsewhere —
`testing/performance-methodology.md` already names ADR 0016 explicitly (item 10: "requests at and near every proposed
ADR-0016 size/count boundary..."), so there was nothing further to add.

## Verification

| 012's claim                                                                                                                   | Verification                                                                                                                                                                                                                                                                                                                                                                                                     | Result                                                                                                                      |
|-------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------|
| ADR 0015 now points to ADR 0014's clock-model rigor, conditionally                                                            | Decision-item 12 reads: "If the selected mechanism uses timestamps or validity intervals rather than monotonic version/generation evidence, it must define clock-skew, delay, and conservative uncertainty assumptions with the same rigor required for time-based freshness by [ADR 0014]."                                                                                                                     | **Confirmed**, and correctly conditional — it does not force a time-based model, select one, or change either ADR's status. |
| `09-security-and-transport.md` now names ADR 0016 as the owner of `Exchange` numerical limits                                 | "Exact numerical limits, admission/rejection semantics, and their compatibility contract remain open under [ADR 0016]..."                                                                                                                                                                                                                                                                                        | **Confirmed.**                                                                                                              |
| `12-operations-and-slo.md` now names ADR 0016 as the owner of admission-control bounds                                        | "Exact numerical bounds, admission layers, rejection semantics, and compatibility remain open under [ADR 0016]..."                                                                                                                                                                                                                                                                                               | **Confirmed**, and phrased consistently with `09`'s wording rather than drifting into different language for the same fact. |
| No ADR status changed; index still shows 0001–0006 Accepted, 0007–0016 Proposed                                               | Read `docs/adr/README.md` directly.                                                                                                                                                                                                                                                                                                                                                                              | **Confirmed**, exact match.                                                                                                 |
| Lookback found nothing missing or incorrect in assessments 008 or 010                                                         | I independently re-verified both of these documents in rounds 009 and 011 respectively and reached the same conclusion each time. 012's lookback doesn't contradict either of my own independent passes.                                                                                                                                                                                                         | **Confirmed**, consistent with prior independent verification.                                                              |
| (Checked independently, not a 012 claim) Whether any other document makes the same unowned-limit claim `09`/`12` used to make | `testing/performance-methodology.md` already cites ADR 0016 by number; `client-v1.proto`'s `limit`/size-bearing fields (e.g. `ScanRequest.limit`) carry no per-field ADR pointer, but none of the other already-annotated fields (`StalenessBound`) established that as a required pattern for every size field — only for fields whose doc-comment already asserted an unstable contract. No genuine gap found. | **No further correction needed.**                                                                                           |

## Approval decisions

| # | Item                                            | Approval     | Note                                                                                               |
|---|-------------------------------------------------|--------------|----------------------------------------------------------------------------------------------------|
| 1 | ADR 0015 → ADR 0014 conditional cross-reference | **Approved** | Correctly conditional, doesn't select a model, doesn't touch either ADR's status.                  |
| 2 | `09` → ADR 0016 ownership link                  | **Approved** | Closes exactly the gap found in round 011.                                                         |
| 3 | `12` → ADR 0016 ownership link                  | **Approved** | Same, and phrased consistently with `09`'s version.                                                |
| 4 | ADR-status pass (no changes)                    | **Approved** | Correct — none of the ten Proposed ADRs contains a selected mechanism yet, so none should move.    |
| 5 | Lookback over assessments 008 and 010           | **Approved** | Matches my own independent verification of both documents in prior rounds; no contradiction found. |

Nothing in 012 is dismissed, and nothing needs to be sent back to discussion. This is the fourth consecutive assessment
round (008, 010, 012, and by extension the reviews between them) with no factual correction required — the chain has
converged on a stable, well-understood pattern for how these commissioning ADRs get refined without anyone jumping ahead
to a status they haven't earned.

## Assessment 012 score

**9.2 / 10** — the highest yet, on the strength of a clean self-audit (the 008/010 lookback) in addition to accurate
handling of the three new cross-references.

| Dimension        | Score    | Basis                                                                                                                                                                                |
|------------------|----------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Factual accuracy | 10 / 10  | Every claim checked, including the lookback's own claims about 008 and 010, verified true.                                                                                           |
| Calibration      | 9.5 / 10 | Explicitly distinguishes "ownership repair" from "resource-policy decision" for the `09`/`12` links and correctly keeps the ADR 0015/0014 link conditional rather than prescriptive. |
| Completeness     | 8.5 / 10 | The lookback scope (re-checking 008 and 010) is a genuinely useful self-correcting technique; I found nothing it missed within or adjacent to its stated scope.                      |
| Actionability    | 9.5 / 10 | The applied diff matches its disposition table exactly; the approval boundary remains as disciplined as every prior round.                                                           |

No design-wide re-score and no ADR-by-ADR pass this round, since neither was asked for this time — this document is
scoped to assessment 012 alone, per your request.
