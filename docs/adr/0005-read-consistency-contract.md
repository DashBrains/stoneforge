# ADR 0005: Read consistency contract

- **Status:** Accepted
- **Date:** 2026-08-29

## Context

A replicated range can serve reads from a leader or followers, but those choices differ materially in freshness, availability, latency, and required coordination. An implicit policy forces clients to infer behavior from topology and makes retries unsafe during leadership changes.

## Direction

Expose read consistency as an explicit request field. The proposed v1 values are:

| Mode | Intended contract |
| --- | --- |
| `LINEARIZABLE` | Return a value that reflects a single-copy linearizable point during the RPC. A newly elected leader first commits a current-term entry (normally a no-op), or proves an equivalent library-specific safe-read condition, then uses a ReadIndex/quorum-confirmation barrier and waits for local apply. |
| `SERIALIZABLE` | Read committed, locally applied leader state without promising real-time ordering relative to concurrently completed operations. |
| `BOUNDED_STALENESS` | Proposed only: a current replica may serve when it satisfies the time/evidence-age and/or applied-index lag model selected by ADR 0014; the current field names do not yet define that model. |
| `STALE` | A current replica may return its locally applied state without a leader round trip or freshness bound. The response includes the applied index and observed age when available. |

`LINEARIZABLE` is the recommended SDK default for point reads and scans when an SDK exposes that choice. The server rejects an unspecified wire value and never chooses a consistency mode on the caller's behalf. A request that cannot satisfy its selected mode returns a retryable domain error rather than silently weakening consistency. The response includes the range identifier, descriptor generation, routing epoch, serving replica, applied index, known commit index, and observed age so callers can diagnose staleness and reroute safely.

Consistency applies to the complete operation: a scan must not mix results from different read points within a range. Multi-range scan semantics are deferred; until specified, a scan request is range-local.

## Consequences

- The API makes latency/freshness trade-offs visible and testable.
- Follower reads require response metadata and client acceptance of staleness.
- Leadership changes may cause retryable `NOT_LEADER` or `RETRY_LATER` responses for strong reads, including while a newly elected leader has not yet committed a current-term entry and is therefore not read-ready.
- The wire value remains mandatory: an unspecified mode is rejected rather than defaulted by the server.

## Resolved directions

- Read consistency is requested explicitly rather than inferred from whichever replica receives the RPC.
- The API reports serving metadata for read results.
- The server never silently downgrades a requested consistency level.

## Open implementation choices

- Whether a future leader-lease mode is worth exposing separately after its clock and transfer assumptions are specified.
- ReadIndex batching.
- The bounded-staleness time source, event model, conjunction rule, and admission formula tracked by [ADR 0014](0014-bounded-staleness-time-model.md).
- Cross-range scan and historical/MVCC read semantics.
