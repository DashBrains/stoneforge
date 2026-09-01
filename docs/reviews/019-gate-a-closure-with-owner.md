# Gate-A closure with named owner, and the open-source correction

> **Status:** applied. This document records the owner's sign-off, the open-source design correction, and the resulting Gate-A completion of all eight decision packages. No ADR status changed.

- **Context:** the project owner named themself as decision owner and required approver for the decision-package portfolio, and corrected a design assumption: Stoneforge is a self-hosted open-source project, not an enterprise closed-source product.
- **Date:** 2026-08-31

## What changed this round

**The correction.** The ADR 0015 (bootstrap authority) package originally recommended a separate "Enterprise Bootstrap Authority" — a standing, deployment-operated, threshold-signing service. That's the wrong shape of dependency for a project whose users are self-hosters, not enterprises with dedicated security teams and signing infrastructure. It's been rewritten: trust now roots in an operator-generated cluster CA plus a one-time join token distributed out of band at first formation (exactly how etcd, Consul, CockroachDB, and Kubernetes all bootstrap), and ongoing enrollment freshness is anchored in the metadata Raft quorum's own linearizable committed state once it exists — reusing consensus the system already needs instead of standing up a second one just for bootstrap. It still satisfies every one of ADR 0015's invariants, including the freshness/anti-replay requirement that made the naive "just re-check a static signed manifest" alternative insufficient — it just gets there without a new service.

**The real gap closed.** The retention/limits package (0007/0016) now requires that a client's session identifier be durable across process/connection restarts, not freshly minted on every reconnect — otherwise a client that crashes mid-retry can never learn whether its mutation committed, which defeats the point of the idempotency mechanism it's built on. This was a genuine design gap, not a process formality.

**Ownership.** All eight packages now record the project owner as decision owner and required approver, rather than the placeholder enterprise roles (named security owner, product owner, operations/SRE representative) the original packages assumed. For a project this size, that's honest, not a shortcut — pretending those are separate people would be worse documentation, not better governance.

**Independent review.** This review chain served as the independent Gate-A reviewer for all eight — a role distinct from ownership, which is why it's still meaningful even though the owner and reviewer are, in the practical sense, working closely together on this: the review found and required a fix (the session-identity gap) before signing off, rather than approving on request.

## Result

All eight decision packages are now **Gate-A decision complete**:

| Package | Status |
| --- | --- |
| 0015 — Bootstrap authority | Gate-A decision complete, redesigned for open-source fit |
| 0008/0007 — Authorization and replay | Gate-A decision complete |
| 0007/0016 — Retention, limits, admission | Gate-A decision complete, with the session-durability fix |
| 0014 — Bounded-staleness time model | Gate-A decision complete |
| 0012/0009 — Transition publication and epochs | Gate-A decision complete |
| 0010 — Sealed backup | Gate-A decision complete |
| 0011 — Production topology | Gate-A decision complete (no profile change; current three-zone policy stands) |
| 0013 — Raft log / I-O isolation | Gate-A decision complete on methodology; backend selection correctly still deferred to benchmark evidence, which is the right call for a question that genuinely needs measurement, not opinion |

## What this does and doesn't mean

**It means:** every one of the ten ADRs that was Proposed with only requirements now has a concrete, owner-approved, independently-reviewed design behind it. That's real progress — the design-decision phase of this project is now complete for all sixteen ADRs (six Accepted outright in earlier rounds, ten with an approved Gate-A design here).

**It does not mean:** any ADR is Accepted. Per the acceptance program's own rule, only Gate B — the design actually implemented, its required P0 evidence executed and passing, and an independent evidence assessment — can move an ADR's status. That hasn't started; the repository still has no distributed implementation. Gate-A approval also doesn't, by itself, rewrite the authoritative architecture/API/runbook documents to describe the selected designs — the acceptance program calls that a separate "Gate-A application" step, and it hasn't been done yet either. `docs/adr/README.md` still correctly shows ADRs 0001–0006 Accepted and 0007–0016 Proposed, and that's accurate.

## Next step, if you want one

Two honest options from here, and they're not mutually exclusive:

1. **The Gate-A application** — go through `architecture/02`, `09`, `01`, `03`–`07`, `12`, the three proto files, the operations runbooks, and the error model, and align them with the eight selected designs (still describing them as Proposed/not-implemented, but replacing the old placeholder sketches with what was actually decided — e.g., swapping the bootstrap runbook's stale manifest sketch for the operator-CA/join-token design). This is real documentation work, comparable in size to earlier rounds of this chain.
2. **Start implementation** — the designs are concrete enough now to build against, starting with A1 (bootstrap) since everything else depends on it.

Say which, or both, and I'll get started.
