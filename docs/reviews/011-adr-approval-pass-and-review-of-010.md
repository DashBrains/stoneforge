# Review of assessment 010, and a third approval pass on the Proposed ADRs

> **Status:** approved and applied. Part A confirms assessment 010 and its applied requirements; Part B adds mechanism-neutral ownership cross-references without selecting a mechanism or changing any ADR status.

- **Documents covered:** [010 — assessment of review 009, applied clarifications](010-assessment-of-review-009-applied-clarifications.md), the applied diff against `docs/` since review 009 (ADR 0015/0016 amended; ADR 0007 amended; `docs/architecture/02`, `api/error-model.md`, `testing/correctness-matrix.md`, `testing/fault-injection-plan.md` updated), and `docs/adr/README.md` as it now stands (16 ADRs: 0001–0006 Accepted, 0007–0016 Proposed).
- **Date:** 2026-08-31
- **Purpose:** (A) verify assessment 010 against what was actually applied, same Approved/To-be-discussed treatment as every prior round. (B) A third ADR-by-ADR approval pass over the ten still-Proposed ADRs.

---

## Part A — Review of assessment 010

### Verdict

010 is accurate on every claim I checked, and its central discipline — adding requirements and test obligations without ever selecting a mechanism — was followed exactly in the applied diff. All four of its findings were independently valid corrections of real gaps in ADR 0015/0016 (three of which trace back to my own round-9 feedback; the fourth, the three-way pressure taxonomy split between temporary/permanent/retained-proof, is 010's own contribution and is the most technically substantial thing it added).

### Verification of what 010 asked for against what exists

| 010's finding | Verification | Result |
| --- | --- | --- |
| ADR 0015 needs a fail-closed/no-silent-TOFU invariant | New decision-item 11 and a matching required invariant exist verbatim: "fail closed rather than silently enabling trust on first use, skipping certificate-chain or expected-identity validation, or accepting an endpoint without the accepted authority binding." | **Confirmed.** |
| ADR 0015 needs bootstrap-artifact freshness/anti-replay independent of restore epochs | New decision-item 12 (six sub-questions) and a matching invariant exist; the required-verification paragraph now explicitly adds replay testing "without relying on a restore-epoch change." | **Confirmed.** |
| ADR 0016 and ADR 0007 need a shared pressure-ownership boundary (temporary / permanent / retained-proof) | Both ADRs now cross-reference each other by number in context, decision list, invariants, and required verification. ADR 0007 item 6 and its capacity-pressure invariant now explicitly distinguish "proof-endangering retained-table pressure" from "transient general admission pressure and permanent per-command size/count violations governed by ADR 0016." ADR 0016 gained a matching decision-item 12 and invariant. | **Confirmed, and applied symmetrically in both directions.** |
| ADR 0016 needs to close `api/error-model.md`'s existing open question about `INVALID_KEY`/`INVALID_ARGUMENT` vs. an additive reason | ADR 0016 decision-item 7 now names the error model directly and the file itself links back: `error-model.md` now states the three-way pressure distinction and explicitly assigns the choice to ADR 0016. | **Confirmed, closed the loop in both directions.** |
| Extend correctness/fault-injection coverage for all four | `testing/correctness-matrix.md` gained a `Bootstrap trust` row and extended the `Idempotency`, `Authorization`, `Resource limits`, and `Error conformance` rows; `testing/fault-injection-plan.md` gained a `Retained idempotency capacity pressure` row and a `Bootstrap authority substitution` row, plus an extended `Authorization across routing change` row. | **Confirmed**, and each new/extended row's oracle matches the specific invariant it's testing rather than being generic filler. |

### Approval decisions

| # | Item | Approval | Note |
| --- | --- | --- | --- |
| — | ADR 0015 fail-closed/anti-TOFU invariant | **Approved** | Correctly applied as a requirement, not a selected mechanism. |
| — | ADR 0015 artifact freshness/anti-replay | **Approved** | Correctly scoped as independent of restore-epoch fencing rather than folded into it. |
| — | ADR 0007/0016 pressure-ownership boundary | **Approved** | The strongest addition this round — a real, previously-unnamed three-way ambiguity, now symmetrically cross-referenced and testable. |
| — | ADR 0016 / error-model closure | **Approved** | Closes an open question that had been sitting in `error-model.md` since round 5 without ever being assigned an owner. |
| — | Extended test coverage | **Approved** | Every new/extended row ties to a specific invariant rather than being a vague addition. |

Nothing in 010 is dismissed, and — as with 008 and 009 — I found no place where it mischaracterized review 009. The chain has now produced three consecutive assessment rounds with zero factual corrections needed, which says more about how tightly scoped the commissioning-ADR pattern has become than about diminishing scrutiny; see the new findings in Part B below, which came from re-reading the current files fresh rather than only checking 010's specific claims.

---

## Part B — Third approval pass on the Proposed ADRs

Same ten ADRs as last round (0007–0016); none is ready to move to Accepted, for the same structural reason as before — each is still, correctly, a requirements/commissioning record rather than a selected mechanism. ADRs 0001–0006 remain correctly Accepted and are not re-litigated here.

### Confirmed still correctly open, no new gap found

**ADR 0007 — Idempotency retention and GC.** Not ready to accept. The new ADR 0016 pressure-boundary cross-reference is correctly applied. No new gap found this round.

**ADR 0008 — Authorization resource boundaries.** Not ready to accept. Unchanged since round 8; no new gap found.

**ADR 0009 — Routing-epoch allocation.** Not ready to accept. Unchanged since round 8; no new gap found.

**ADR 0010 — Backup coordination and sealed snapshots.** Not ready to accept. Unchanged since round 8; no new gap found.

**ADR 0011 — Production topology profiles.** Not ready to accept — still a product decision outside this review's authority, correctly untouched.

**ADR 0012 — Reconfiguration publication and fencing.** Not ready to accept. Unchanged since round 8; no new gap found.

**ADR 0013 — Raft-log backend and I/O isolation.** Not ready to accept. Unchanged since round 8; no new gap found.

**ADR 0014 — Bounded-staleness time model.** Not ready to accept. One observation carried into Part B below (its relationship to ADR 0015's new freshness work).

### New this round

**ADR 0015 — Bootstrap discovery and authentication: still not ready to accept, correctly.** The two additions from round 9 are well-integrated. One new cross-reference worth adding: ADR 0015's freshness/anti-replay item (12) already lists "version, generation, validity interval, or supersession relation" as candidate artifact fields — the same tension ADR 0014 was created to resolve for bounded staleness (a clock-independent version/generation counter vs. a clock-dependent timestamp/validity-interval scheme). **Recommend a one-line cross-reference from ADR 0015 to ADR 0014's precedent**: if the eventual bootstrap-freshness mechanism uses a validity interval or timestamp rather than a monotonic version/generation, it must state its clock-skew and delay assumptions with the same rigor ADR 0014 requires for `max_age_ms` — otherwise the corpus would end up making the same class of decision twice, once rigorously (0014) and once informally (0015).

**ADR 0016 — Resource limits and admission contract: still not ready to accept, correctly.** The pressure-boundary and error-model work is strong. One inconsistency found on a fresh read of the surrounding documents: **`internal-raft-v1.proto`'s `Exchange` comment already says "ADR 0016 must define enforceable encoded limits and rejection semantics" for peer envelope/batch sizes, but `09-security-and-transport.md`'s parallel prose — which makes the identical claim ("bounded envelopes and append batches... exact numerical limits... remain open") — does not reference ADR 0016 at all, and neither does `12-operations-and-slo.md`'s admission-control section, which discusses the same bounded-queue/fairness requirement.** This is the same class of ownership-drift finding this review chain caught in round 1 (the documentation ownership table) and round 7 (ADR 0006's prose vs. `admin-v1.proto`): one artifact (the proto) was updated to name its authority and the parallel prose describing the identical requirement wasn't. **Recommend adding the same `ADR 0016` cross-reference to `09`'s Exchange-fairness sentence and, where it discusses numerical bounds, to `12`.**

### Outstanding

Nothing new. The staged decision queue from review 009/010 stands unchanged: authority/client-safety decisions first (ADR 0015, ADR 0008+ADR 0007's joint revocation rule, ADR 0007's own mechanism, ADR 0016, ADR 0014), then transition/recovery protocols (ADR 0012+0009 as a pair, ADR 0010), then product scope and performance mechanisms (ADR 0011, ADR 0013).

---

## Assessment 010 score

**9.0 / 10** — consistent with the last two rounds' calibration; the one point held back is for scope rather than accuracy.

| Dimension | Score | Basis |
| --- | --- | --- |
| Factual accuracy | 10 / 10 | Every claim checked (invariant text, cross-reference symmetry, error-model closure, test-row additions) verified true against the actual files. |
| Calibration | 9.5 / 10 | The temporary/permanent/retained-proof pressure taxonomy is a genuinely well-drawn distinction that prevents three real failure modes from being silently conflated, without picking a mechanism for any of them. |
| Completeness | 8 / 10 | Thorough within its stated scope (the four round-9 findings), but that scope was narrower than a fresh full read of the affected files — it didn't surface the ADR 0014-precedent cross-reference for ADR 0015's freshness model or the `09`/`12` vs. `internal-raft-v1.proto` cross-reference drift on ADR 0016, both found independently in Part B above. Neither is a defect in what 010 covered, just outside what it set out to cover. |
| Actionability | 9.5 / 10 | The applied diff matches the assessment's disposition table almost line for line, including the test-coverage extensions. |

No design-wide re-score this round, consistent with the standing instruction.
