# ADR 0007: Idempotency retention and garbage collection

- **Status:** Proposed
- **Date:** 2026-08-29
- **Release impact:** Blocker for distributed mutation implementation and production-readiness claims

## Context

Stoneforge mutations carry a stable idempotency identity so a client can retry an indeterminate result without producing another logical mutation. The range state machine persists the deterministic result and deduplication record atomically with user state and applied progress. Range splits must preserve this knowledge when ownership moves to children.

Before the Gate-A selection, the design did not define how long that knowledge is retained, how it is garbage-collected, or what happens when a client retries after the system can no longer prove the original result. Infinite retention is unbounded; uncoordinated deletion can silently convert an old retry into a new mutation. This decision is therefore a safety and capacity contract, not an implementation detail.

## Gate-A selected protocol requirements

Before distributed writes are implemented, the selected Proposed protocol must define:

1. the externally stated retained horizon and the information clients need to remain within it;
2. identity and request-fingerprint rules, including conflict detection;
3. a stable post-expiry outcome that never silently treats an uncertain retry as a new operation;
4. a replicated, deterministic garbage-collection watermark or equivalent protocol;
5. crash atomicity between GC progress, deduplication deletion, state-machine apply, and durable response metadata;
6. pressure behavior when retained state approaches configured limits or GC cannot advance, distinguishing proof-endangering retained-table pressure from transient general admission pressure and permanent per-command size/count violations governed by [ADR 0016](0016-resource-limits-and-admission-contract.md);
7. representation in Raft snapshots, recovery, and snapshot installation;
8. ownership and transfer across split planning, fence, child bootstrap, publication, and parent retirement;
9. compatibility rules for changing the horizon or durable representation across upgrades; and
10. interaction with authorization changes, including whether and under which identity checks a retained result may be replayed after the original principal's permission is revoked.

**Gate-A selected direction:** use a replicated, range-local session/sequence result ledger with replicated per-scope high-water, retention-floor, and tombstone state. Mutation identity is `(authorization/idempotency scope, caller-generated durable client session identifier, monotonically increasing sequence)`; equal-fingerprint retries return the stored result, differing fingerprints return `IDEMPOTENCY_CONFLICT`, and retired/gapped proof returns the explicit proposed `IDEMPOTENCY_EXPIRED` outcome without reproposal. GC is a replicated atomic control transition, snapshots and split handoff preserve retained records and tombstones, and proof-endangering retention pressure is distinct from temporary admission and permanent limit rejection. The exact retained-horizon policy, its values, and wire tokens remain non-final and all verification remains planned. This Gate-A selection does not change this ADR's Proposed status or release impact.

## Required invariants

- Within the configured retained horizon selected for Gate-B acceptance, replaying the same identity and request fingerprint returns the original deterministic result without reapplying the mutation.
- Reusing an identity with a different request fingerprint is rejected.
- After the retained proof expires, the server returns the Gate-A-selected explicit post-expiry outcome; it never guesses that the old mutation did or did not commit and never silently submits it as new.
- GC decisions are replicated and recoverable. Leader change, restart, log replay, or snapshot installation cannot resurrect deleted proof inconsistently or delete proof before the committed watermark permits it.
- A split preserves retry safety for every identity still retained at its fence. Exactly one successor owns or can resolve each retained identity needed by the keys it inherits.
- Capacity pressure fails visibly and conservatively rather than dropping deduplication records outside the selected Proposed protocol. Retained-proof pressure is not silently reclassified as ordinary retryable overload or as a permanent request-shape violation; ADR 0007 and ADR 0016 must expose a consistent distinction.
- A retry after authorization or principal-state change follows one explicit, auditable rule shared with ADR 0008; replay handling cannot create a new effect or bypass the Gate-A-selected current-authorization contract.

## Evaluation questions

Gate-B evaluation of the selected mechanism must cover client clock independence, idle clients, malicious identity growth, per-range memory/disk amplification, split fan-out, snapshot size, operational observability, compatibility, and recovery after prolonged outage.

## Required verification

P0 tests must inject faults around expiry and every durable GC transition, including:

- retry immediately before, at, and after the horizon boundary;
- request-fingerprint conflict before and after compaction;
- leader change and process/power loss during GC;
- snapshot creation, transfer, installation, and recovery around the watermark;
- split fence, child bootstrap, directory publication, retry to either side, and parent cleanup;
- GC backlog, retained-table capacity pressure, and disk-pressure behavior, separately from temporary admission overload and permanent per-command limit rejection under ADR 0016;
- mixed-version operation while durable formats or horizon policy evolve compatibly; and
- permission revocation between original commit and retry, including deterministic result handling, denial behavior, and audit evidence under the policy selected with ADR 0008.

## Consequences while proposed

- Retry guarantees in architecture documents are qualified to the retained horizon.
- Distributed mutation implementation and production-readiness claims remain blocked. Gate-A selection alone does not lift the block; the selected mechanism must be implemented, verified, and accepted at Gate B.
- The canonical error model's selected post-expiry direction remains non-final until Gate B.
- Implementations may prototype only behind an unstable, non-production contract and must not substitute an unreviewed alternative for the selected protocol.
