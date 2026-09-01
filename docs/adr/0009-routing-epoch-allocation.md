# ADR 0009: Routing epoch allocation

- **Status:** Proposed
- **Date:** 2026-08-29
- **Release impact:** The routing-epoch mechanism must be accepted before the metadata directory implementation is treated as complete.

## Context

ADR 0002 accepts one globally monotonic `routing_epoch` for the V1 directory, and the architecture retains one metadata Raft range. Before the Gate-A selection, the design did not say whether the epoch was the committed metadata revision itself, a value allocated inside the same metadata transaction, or another value. It therefore cannot yet prove atomic descriptor/epoch publication or precisely describe crash and retry behavior. [ADR 0012](0012-reconfiguration-publication-and-fencing.md) separately decides which reconfiguration events publish descriptors and advance generations/epochs; that mapping directly constrains allocator frequency and concurrency.

## Gate-A selected mechanism requirements

The selected Proposed mechanism defines:

1. the source and durable representation of each epoch;
2. the transaction or committed metadata entry that binds an epoch to every descriptor it publishes;
3. monotonicity, non-reuse, and overflow behavior;
4. retry behavior after an indeterminate metadata mutation;
5. leader-change, restart, snapshot, and restore behavior;
6. whether one metadata commit can publish multiple descriptors at one epoch;
7. how clients compare and cache epochs across lookup responses; and
8. observability for allocation latency, queue depth, and stale-route churn.

**Gate-A selected direction:** use the phase-publication mapping selected with ADR 0012 and a transaction-local, globally monotonic allocator. The metadata range persists `next_routing_epoch` and `restore_epoch`; a directory transaction assigns one epoch to its entire atomic descriptor change set, writes an audit/idempotency record keyed by `transaction_id`, and advances the allocator in the same committed entry. Retries reuse the transaction ID and read the audit record after an unknown response. The durable epoch identity is `(restore_epoch, routing_epoch)`; epoch zero is reserved, restores create a new restore epoch, and exhaustion fails closed rather than wrapping. This selection does not make the allocator implemented, complete, or accepted; all required evidence remains planned.

## Preserved V1 direction

- One metadata Raft range remains the initial authority.
- The global routing epoch remains part of the accepted routing contract.
- Descriptor publication and its advertised epoch must be atomic.
- Epochs never regress or get reused within one restore epoch.
- Metadata sharding or removal of the global epoch requires measured failure against an accepted reference-topology SLO and a superseding ADR.

## Required verification

Tests must cover concurrent multi-descriptor publication, leader loss before and after commit, retry after unknown response, snapshot/recovery, restore-epoch change, monotonic cache observation, and sustained control-plane churn. The existing performance methodology is the evidence source; no universal operations-per-second threshold is accepted here.
