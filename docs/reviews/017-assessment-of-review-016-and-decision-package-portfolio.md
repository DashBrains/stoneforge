# Assessment of review 016 and the decision-package portfolio

> **Status:** proposed assessment for approval. This document independently assesses review 016, records the two process corrections applied to review 015, and commissions candidate packages for ADRs 0007–0016. It does not approve a package selection, change an ADR status, or lift a release block.

- **Review assessed:** [016 — review of assessments 014 and 015](016-review-of-014-015-and-closure-decision.md)
- **Assessment date:** 2026-08-31
- **Applied process document:** [015 — Proposed ADR acceptance program](015-proposed-adr-acceptance-program.md)
- **Candidate portfolio:** [ADR decision-package portfolio](../decisions/README.md)
- **Method:** verify each review-016 claim against the ADR index, remaining Proposed ADRs, review 015, test-strategy status, and current repository implementation; distinguish valid process correction from unselected technical design

## Executive conclusion

Review 016 is accurate and worth applying. It correctly concludes that the requirements-refinement cycle can close while ADRs 0007–0016 remain Proposed. It also identifies two real operating-process gaps in review 015:

1. Gate A must require a substantive reviewer independent of the package author and sole decision owner.
2. Gate-B eligibility must aggregate every required P0 scenario across every evidence class listed for the ADR.

Both corrections have been applied to review 015. The program now defines explicit package workflow states and makes clear that they are not additional ADR statuses.

Review 016 does **not** select a trust, authorization, idempotency, resource, time, transition, epoch, backup, topology, or storage mechanism. Its approval of the process cannot promote an ADR or authorize source contracts that imply one of those mechanisms is already selected. The new portfolio therefore contains candidate recommendations, not approved decisions.

## Review-016 disposition

| Finding | Independent assessment | Applied result |
| --- | --- | --- |
| Review 014 accurately closes requirements-only refinement | **Valid.** The prior rounds converged without a new factual correction. | The decision-package portfolio replaces another broad requirements audit. |
| ADRs 0007–0016 cannot yet be Accepted | **Valid and load-bearing.** Each still lacks a selected, implemented, evidenced mechanism or profile. | No ADR header or index row changes. |
| Review 015 two-gate lifecycle and dependency bundles are sound | **Valid.** They separate selection from implementation evidence and preserve coupled decisions. | Used as the portfolio lifecycle and ordering authority. |
| Gate A lacks independent approval | **Valid.** Self-approval would weaken the selection gate and contradict the independent-review model used at Gate B. | Review 015 now requires a named reviewer who did not author the package and is not the sole decision owner. |
| Gate B lacks scenario-to-ADR aggregation | **Valid.** Per-scenario states otherwise permit incomplete evidence to appear ready at ADR level. | Review 015 now requires every required P0 scenario in every listed evidence class to be `passing` or approved `not-applicable`. |
| ADR 0015 should be the first executable package | **Valid.** It is the authority root for exposed clients and distributed node admission. | A1 remains the first Gate-A review, while all eight package drafts are available for coordinated refinement. |

Nothing in review 016 is dismissed. Its invitation to start only ADR 0015 is expanded into an all-ADR candidate portfolio because the requested scope is all remaining ADRs; dependency ordering and the requirement that A1 be reviewed first remain unchanged.

## Applied process corrections

### Independent Gate-A review

A package cannot become `Gate-A decision complete` merely because its author or sole selector recommends a candidate. It must record:

- package author;
- accountable decision owner;
- required domain approvers;
- an independent substantive reviewer who is neither the author nor the sole decision owner; and
- each disposition.

This rule does not transfer accountability away from security, product, operations, API, or distributed-systems owners. It prevents the selected design from being self-approved.

### Aggregate Gate-B eligibility

The evidence ledger is evaluated as a complete set. An ADR is not Gate-B eligible unless every required P0 scenario in every evidence class named by the program tracker is either:

- `passing` with retained reproducible artifacts; or
- `not-applicable` with an explicit approved rationale.

A required row that is absent, `planned`, `implemented`, or `quarantined` blocks eligibility. Independent evidence assessment and explicit acceptance approval are still required after this aggregate condition is met.

## Candidate package program

The [portfolio index](../decisions/README.md) commissions eight dependency-ordered drafts covering all remaining ADRs:

1. ADR 0015 bootstrap authority;
2. ADR 0008 with ADR 0007 replay after revocation;
3. ADR 0007 with ADR 0016 retention, limits, and admission;
4. ADR 0014 bounded-staleness time semantics;
5. ADR 0012 with ADR 0009 transition publication and routing epochs;
6. ADR 0010 sealed backup;
7. ADR 0011 production topology profiles; and
8. ADR 0013 Raft-log backend and I/O isolation.

Each package uses review 015's full decision template, compares implementable alternatives, recommends one candidate direction, maps future contract effects, specifies P0 evidence, and begins with every evidence record `planned`.

A recommended candidate is deliberately stronger than another requirements list, but weaker than a selected project decision. Until owner and independent Gate-A dispositions exist, every package remains `Draft` and cannot be applied to the owning ADR or authoritative design sources as a committed mechanism.

## Safe status boundary

This assessment and the candidate portfolio do not authorize:

- changing ADRs 0007–0016 or their index rows from Proposed;
- changing a design document from Proposed to Current;
- stabilizing a protobuf field, error reason, numerical limit, durable representation, or scheduler;
- claiming a P0 scenario is implemented or passing;
- removing a release blocker; or
- claiming distributed readiness from the local RocksDB prototype.

The current source tree has no distributed Raft, gRPC, routing, authorization, bootstrap, admission, backup, or multi-node verification implementation. All candidate evidence ledgers therefore remain `planned`.

## Gate-A application boundary

After a package receives named owner, required approver, and independent reviewer approval, a separate reviewed Gate-A application should:

1. change the package disposition to `Gate-A decision complete`;
2. align the owning ADR's decision and consequences while retaining its Proposed header;
3. update affected authoritative architecture, API, error, runbook, compatibility, and verification specifications;
4. resolve or explicitly defer every source-impact item in the package trace; and
5. preserve the release block pending Gate B.

No package in this portfolio has completed that application.

## Gate-B acceptance boundary

A future Gate-B application must prove the selected implementation against the package's entire required P0 ledger, retain reproducible artifacts, receive independent evidence assessment, and receive explicit approval for the exact release claim. Only that application may update the owning ADR header and `docs/adr/README.md` row to Accepted together.

Current status remains: ADRs 0001–0006 Accepted; ADRs 0007–0016 Proposed.
