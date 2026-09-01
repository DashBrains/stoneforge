# T0014-03 — `STALE` serving path

| Field | Value |
| --- | --- |
| ADR | [0014 — Bounded-staleness time model](../../adr/0014-bounded-staleness-time-model.md) |
| Decision package | [Staleness time model](../../decisions/0014-staleness-time-model-decision-package.md) §8 ""STALE" and API evolution" |
| Bundle | A4 |
| Type | Build |
| Status | Not Started |
| Depends on | T0014-01 |

## Scope

Implement `STALE` reads as a self-consistent local applied read with no admission freshness requirement, exposing evidence metadata only when valid evidence exists and is clearly labeled replication-evidence age — omitting the field rather than emitting an ambiguous zero when no valid evidence exists.

## Acceptance criteria

- [ ] `STALE` never blocks on evidence validity — it always serves the local applied state.
- [ ] Age metadata is present only when backed by valid `E`; absent otherwise (not a fabricated zero).
- [ ] `STALE` never acquires an implied freshness guarantee merely because a metadata field is present.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Staleness time model §8](../../decisions/0014-staleness-time-model-decision-package.md). |
