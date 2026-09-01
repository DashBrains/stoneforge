# ADR decision-package portfolio

> **Status:** all eight packages are Gate-A decision complete. The project owner has named themself decision owner and required approver for every package — appropriate for an open-source project of this size, where separate named security/product/operations roles don't exist and shouldn't be pretended into existence. This review chain served as the independent Gate-A reviewer for each. Gate-A completion aligns owning design sources with a selected direction; it does **not** change any ADR status or lift any release block — that requires Gate B: real implementation plus passing required evidence.

This directory separates concrete mechanism and product-profile selection from the completed requirements-review chain. The lifecycle, evidence vocabulary, dependency order, and acceptance rules are defined by the [ADR acceptance program](../reviews/015-proposed-adr-acceptance-program.md).

**Open-source correction:** the original ADR 0015 package recommended a separate, deployment-operated "Enterprise Bootstrap Authority" service. The project owner correctly rejected that as the wrong shape of dependency for a self-hosted open-source project — no realistic self-hoster is going to stand up a threshold-signing service just to bootstrap a KV store. That package has been rewritten to root trust in operator-issued material (a cluster CA plus a one-time join token, distributed out of band) and the metadata Raft quorum's own consensus for ongoing freshness — the same pattern etcd, Consul, CockroachDB, and Kubernetes all use, requiring no standing service. See its revision note for detail.

## Lifecycle

| Package state | Meaning | ADR effect |
| --- | --- | --- |
| `Draft` | Alternatives and a recommended candidate are documented for review. | None; ADR remains Proposed. |
| `Gate-A decision complete` | A named owner, required domain approvers, and an independent reviewer approve one selected design. | Owning design sources may be aligned, but ADR remains Proposed. |
| `Evidence in progress` | Implementation or verification exists, but required evidence is incomplete. | None; release block remains. |
| `Gate-B eligible` | Every required P0 scenario in every listed evidence class is `passing` or approved `not-applicable`. | Eligible for independent evidence assessment and explicit acceptance review. |
| `Accepted ADR` | Gate-B assessment and approval authorize the synchronized status application. | ADR header and index become Accepted together. |

A reviewer is independent for Gate A only when they did not author the package and are not the sole decision owner. `planned`, `implemented`, `quarantined`, failed, missing, or unapproved-`not-applicable` P0 scenarios prevent Gate-B eligibility.

## Dependency-ordered portfolio

| Order | Bundle | Package | Current disposition | Upstream constraint |
| --- | --- | --- | --- | --- |
| A1 | ADR 0015 bootstrap authority | [Bootstrap authority](0015-bootstrap-authority-decision-package.md) | Gate-A decision complete (revised for open-source fit — no standing service) | ADR 0014 not consumed; recommended design uses no time-based freshness. |
| A2 | ADR 0008 with ADR 0007 replay after revocation | [Authorization and replay](0008-0007-authorization-replay-decision-package.md) | Gate-A decision complete | Consumes A1 identity and enrollment boundaries. |
| A3 | ADR 0007 with ADR 0016 retention and admission | [Retention, limits, and admission](0007-0016-retention-limits-decision-package.md) | Gate-A decision complete (client-session-durability requirement added) | Consumes A2 replay-after-revocation rule. |
| A4 | ADR 0014 bounded-staleness time model | [Staleness time model](0014-staleness-time-model-decision-package.md) | Gate-A decision complete | Not needed by A1's selected design. |
| B1 | ADR 0012 with ADR 0009 transition publication and epochs | [Transition and routing epochs](0012-0009-transition-epoch-decision-package.md) | Gate-A decision complete | Publication events determine epoch-allocation workload. |
| B2 | ADR 0010 sealed backup | [Sealed backup](0010-sealed-backup-decision-package.md) | Gate-A decision complete | Preserve lifecycle and recovery invariants. |
| C1 | ADR 0011 production topology | [Production topology](0011-production-topology-decision-package.md) | Gate-A decision complete | Product decision made by the project owner: no profile beyond current three-zone RF=3. |
| C2 | ADR 0013 Raft log and I/O isolation | [Raft log and I/O isolation](0013-raft-log-io-isolation-decision-package.md) | Gate-A decision complete on methodology; backend selection correctly deferred to benchmark evidence | Consumes ADR 0016's Gate-A-selected scheduler/admission assumptions; a backend selection still requires the applicable Gate-B evidence and a package amendment. |

All eight packages have reached Gate-A decision complete. None has reached Gate B — that requires the design to actually be implemented and its required P0 evidence to pass, which has not begun. An approval may not bypass an upstream or coupled decision during implementation.

## Current status boundary

- ADRs 0001–0006 are Accepted.
- ADRs 0007–0016 remain Proposed.
- Existing correctness, fault, compatibility, security, recovery, and performance documents are strategies; package evidence ledgers therefore begin at `planned`.
- No distributed implementation evidence exists in the repository.
- [Review 020](../reviews/020-assessment-of-review-019-and-gate-a-application.md) applies the completed selections across the owning ADRs, architecture, API, error, runbook, compatibility, and verification sources. Those sources describe selected Proposed directions, not implementation or stable release contracts; Gate B remains required for acceptance.
- Only Gate B may authorize an ADR and index status change.

## Gate-A source application

[Review 020](../reviews/020-assessment-of-review-019-and-gate-a-application.md) records the completed source application. The authoritative ADR, architecture, API, error, runbook, compatibility, and verification documents now describe the selected Gate-A directions as **Proposed** and evidence-planned. This application reconciles the bootstrap authority, authorization/replay, retention/limits, staleness, transition/epoch, sealed-backup, topology, and I/O-methodology directions without converting any selected design into an implemented or stable contract.

The only remaining cross-document work is ordinary implementation-era maintenance: future changes must retain the selected direction, update the appropriate authority, and undergo Gate-B evidence review before making an acceptance, release, or stability claim.
