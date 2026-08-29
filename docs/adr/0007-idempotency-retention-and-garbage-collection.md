# ADR 0007: Idempotency retention and garbage collection

- **Status:** Proposed
- **Date:** 2026-08-29
- **Release impact:** Blocker for distributed mutation implementation and production-readiness claims

## Context

Stoneforge mutations carry a stable idempotency identity so a client can retry an indeterminate result without producing another logical mutation. The range state machine persists the deterministic result and deduplication record atomically with user state and applied progress. Range splits must preserve this knowledge when ownership moves to children.

The existing design does not yet define how long that knowledge is retained, how it is garbage-collected, or what happens when a client retries after the system can no longer prove the original result. Infinite retention is unbounded; uncoordinated deletion can silently convert an old retry into a new mutation. This decision is therefore a safety and capacity contract, not an implementation detail.

## Direction requiring approval

Before distributed writes are implemented, V1 must accept a complete idempotency protocol that defines:

1. the externally stated retained horizon and the information clients need to remain within it;
2. identity and request-fingerprint rules, including conflict detection;
3. a stable post-expiry outcome that never silently treats an uncertain retry as a new operation;
4. a replicated, deterministic garbage-collection watermark or equivalent protocol;
5. crash atomicity between GC progress, deduplication deletion, state-machine apply, and durable response metadata;
6. pressure behavior when retained state approaches configured limits or GC cannot advance;
7. representation in Raft snapshots, recovery, and snapshot installation;
8. ownership and transfer across split planning, fence, child bootstrap, publication, and parent retirement; and
9. compatibility rules for changing the horizon or durable representation across upgrades.

No specific time window, sequence scheme, session model, error token, or client workflow is selected by this proposed ADR. Those choices require evidence and separate approval of this record.

## Required invariants

- Within the accepted retained horizon, replaying the same identity and request fingerprint returns the original deterministic result without reapplying the mutation.
- Reusing an identity with a different request fingerprint is rejected.
- After the retained proof expires, the server returns the accepted explicit post-expiry outcome; it never guesses that the old mutation did or did not commit and never silently submits it as new.
- GC decisions are replicated and recoverable. Leader change, restart, log replay, or snapshot installation cannot resurrect deleted proof inconsistently or delete proof before the committed watermark permits it.
- A split preserves retry safety for every identity still retained at its fence. Exactly one successor owns or can resolve each retained identity needed by the keys it inherits.
- Capacity pressure fails visibly and conservatively rather than dropping deduplication records outside the accepted protocol.

## Evaluation questions

The final decision must compare at least time-based, sequence/session-based, and replicated-watermark approaches. Evaluation must cover client clock independence, idle clients, malicious identity growth, per-range memory/disk amplification, split fan-out, snapshot size, operational observability, compatibility, and recovery after prolonged outage.

## Required verification

P0 tests must inject faults around expiry and every durable GC transition, including:

- retry immediately before, at, and after the horizon boundary;
- request-fingerprint conflict before and after compaction;
- leader change and process/power loss during GC;
- snapshot creation, transfer, installation, and recovery around the watermark;
- split fence, child bootstrap, directory publication, retry to either side, and parent cleanup;
- GC backlog and disk-pressure behavior; and
- mixed-version operation while durable formats or horizon policy evolve compatibly.

## Consequences while proposed

- Retry guarantees in architecture documents are qualified to the retained horizon.
- Distributed mutation implementation and production-readiness claims remain blocked.
- The canonical error model cannot freeze a post-expiry reason until this ADR is accepted.
- Implementations may prototype alternative policies only behind an unstable, non-production contract.
