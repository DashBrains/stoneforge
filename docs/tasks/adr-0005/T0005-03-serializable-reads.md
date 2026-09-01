# T0005-03 — `SERIALIZABLE` reads

| Field | Value |
| --- | --- |
| ADR | [0005 — Read consistency contract](../../adr/0005-read-consistency-contract.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Not Started |
| Depends on | T0005-01 |

## Scope

Implement `SERIALIZABLE` reads: leader-only, served from committed locally-applied state without a ReadIndex round trip. (`BOUNDED_STALENESS` and `STALE` are out of scope here — see ADR 0014's tasks.)

## Acceptance criteria

- [ ] Read is served from the leader's current applied state without a quorum round trip.
- [ ] Read never observes an uncommitted entry (still leader-only, still bounded by applied index).
- [ ] Latency is measurably lower than `LINEARIZABLE` for the same key in a benchmark comparison.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0005. |
