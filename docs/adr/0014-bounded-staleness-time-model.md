# ADR 0014: Bounded-staleness time model

- **Status:** Proposed
- **Date:** 2026-08-29
- **Release impact:** `BOUNDED_STALENESS.max_age_ms` and `observed_age_ms` are not stable contracts until this decision is accepted.

## Context

Before the Gate-A application, the client design exposed `max_age_ms`, `max_index_lag`, and `observed_age_ms` without defining the event that starts the age clock, the timestamp authority, or the admission formula. Local elapsed time since a replica observed leader or commit evidence can be clock-independent, but it proves contact/evidence age rather than the actual wall-clock age of a returned value. True value-age semantics require explicit clock-skew, delay, or safe-time assumptions.

## Gate-A selected model

Define `BOUNDED_STALENESS` as local monotonic **replication-evidence age**, not actual value age or safe time. A qualifying record links authenticated leader/commit evidence to the current range, descriptor, assignment, and term, and stores the evidence commit index plus its local monotonic receipt time. At read admission:

- `evidence_age = now_monotonic - receipt_monotonic`;
- `index_lag = max(0, evidence_commit_index - local_applied_index)`;
- `max_age_ms` is required and nonzero;
- a nonzero `max_index_lag` is optional and conjunctive with the age requirement; and
- missing, invalid, or out-of-bound evidence returns the proposed `STALE_READ_UNAVAILABLE` path without silently weakening to `STALE`.

Evidence invalidates on assignment, descriptor, term, or leader change, restart, and relevant snapshot installation; restart begins with no evidence. Response metadata identifies the evidence kind, local evidence age, and linked evidence commit index. It must never describe that age as wall-clock age of a returned value. `STALE` remains a self-consistent local read with no freshness guarantee and may include evidence metadata only when valid qualifying evidence exists.

An actual-value-age or safe-time model is not selected. Introducing one later would require a distinct evidence kind and a superseding decision with timestamp origin, clock-skew, delay, safe-time, and uncertainty assumptions; it cannot redefine existing evidence-age metadata. Field names/numbers, final error mapping, and all verification remain non-final/planned, so this selection does not change the Proposed status or release impact.

## Preserved guarantees

`LINEARIZABLE` reads remain clock-independent and use ReadIndex/quorum confirmation. No implementation may advertise `BOUNDED_STALENESS` as a stable real-time freshness guarantee until this ADR is accepted.

## Required verification

Tests must cover delayed heartbeats, stale commit knowledge, partitions, apply lag, clock skew where applicable, restart, leadership change, both bounds together, and inability to prove a requested bound. The server must reject rather than silently weaken the requested consistency mode.
