# ADR 0002: Range sharding, descriptor generations, and routing epochs

- **Status:** Accepted
- **Date:** 2026-08-29

## Context

A single consensus group cannot scale independent write throughput, replica placement, recovery, and hotspot handling across a distributed keyspace. Clients and nodes also need a safe way to act on cached routing information while ranges split, merge, move, or change membership.

## Decision

Partition the ordered keyspace into non-overlapping, contiguous **ranges**. Each range has:

- a stable unsigned 64-bit `range_id` while that range exists;
- one namespace and a half-open key span `[start_key, end_key)`, where structural absence of `end_key` denotes the unbounded final range and the empty byte string remains a valid key;
- a monotonically advancing per-range `descriptor_generation`;
- a globally monotonic `routing_epoch` identifying the directory revision that published the descriptor;
- an independent Raft group and replica set; and
- a replicated range descriptor that is the authority for its current span, generation, routing epoch, and membership.

A request directed to a range includes the range ID, descriptor generation, and routing epoch used to route it. The receiving replica rejects a mismatched range ID or generation, or a key outside the current descriptor. It may accept an older global routing epoch only when the matching generation proves that this range's ownership, bounds, membership, and serving state are unchanged. A rejection returns the current descriptor when safe to disclose, allowing the caller to refresh and retry without treating the result as an application failure.

Descriptor-changing operations are serialized by a metadata authority and carried out through explicit replicated state transitions. A split creates two successor descriptors with new range identities and generations and advances the routing epoch. A merge is deferred in V1; a future merge protocol must retire its inputs and create or promote a successor descriptor atomically. Replica membership changes advance the affected descriptor generation and routing epoch. Implementations must not make a descriptor visible before the range state machine can safely serve the span it advertises.

## Invariants

1. At any committed metadata revision, every user key in each namespace belongs to exactly one live range.
2. A request is applied only by a replica whose committed descriptor contains its namespace/key and matches the request's range ID and descriptor generation.
3. An older routing epoch is accepted only when the matching descriptor generation proves the addressed range is unchanged.
4. Range operations preserve key order and do not create overlapping serving spans.
5. Range-local Raft log indexes, terms, and leadership are never compared across ranges.
6. Descriptor generations are per-range fencing tokens; routing epochs order directory revisions globally.

## Consequences

- Routing can use caches but must treat descriptor mismatch as a normal retryable condition.
- Splits and moves become explicit control-plane workflows rather than hidden storage-engine behavior.
- Hot ranges can be split and replicas can be placed independently.
- Multi-range operations need a protocol above individual range Raft groups.

## Resolved directions

- The system is a range-partitioned, multi-Raft store.
- Range spans are ordered and contiguous.
- Per-range descriptor generations fence stale ownership and membership; a global routing epoch orders directory revisions.

## Open implementation choices

- Bootstrap metadata-range layout and metadata replication strategy.
- Descriptor lookup cache TTLs, invalidation transport, and retry budgets.
- Exact split/merge workflow, including whether merges are in the first production milestone.
- Replica-reconfiguration algorithm and learner/promotion semantics.
