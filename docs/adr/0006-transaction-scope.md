# ADR 0006: Transaction scope

- **Status:** Proposed
- **Date:** 2026-08-29

## Context

Raft gives a range a totally ordered command log, so a single range can atomically apply a conditional mutation. It does not by itself make an operation spanning independently replicated ranges atomic. Advertising generic transactions before defining coordination, recovery, and isolation would create an ambiguous and unsafe client contract.

## Direction

The initial transaction boundary is one range. A single-range transaction may read and write only keys owned by one descriptor generation and commits as one replicated state-machine command. Conditional puts, deletes, and compare-and-set operations are therefore atomic within that range.

A request that discovers keys in more than one range returns a dedicated `CROSS_RANGE_UNSUPPORTED` error with range descriptors rather than partially applying work or attempting best-effort retries. The public API may carry a transaction identifier and options as forward-compatible design fields, but v1 does not claim atomic cross-range commit.

Cross-range transactions require a future ADR that commits all of the following before they are enabled:

- a coordinator and durable transaction-record placement;
- participant intent format and lock/conflict rules;
- isolation level and timestamp/ordering model;
- commit, abort, heartbeat, recovery, and cleanup protocol;
- behavior under coordinator/participant loss, descriptor changes, splits, and merges; and
- client retry, idempotency, and uncertainty semantics.

## Consequences

- Initial write semantics are clear, testable, and aligned with range-local Raft atomicity.
- Applications needing atomic work across keys must co-locate those keys or implement a compensating workflow until cross-range transactions are introduced.
- Transaction-related API fields must not be interpreted as a promise of distributed transactions.

## Resolved directions

- Range-local atomicity is the initial transaction scope.
- Cross-range requests fail explicitly rather than being partially executed.
- A distributed transaction protocol needs its own decision record and recovery design.

## Open implementation choices

- Conditional-operation API shape and whether it is presented as `Batch`, `Transaction`, or both.
- Isolation semantics inside a range (serializable versus snapshot-style reads).
- Cross-range coordinator design, timestamp oracle needs, intent storage, and retry protocol.
