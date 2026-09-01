# T0014-02 — `BOUNDED_STALENESS` admission formula

| Field | Value |
| --- | --- |
| ADR | [0014 — Bounded-staleness time model](../../adr/0014-bounded-staleness-time-model.md) |
| Decision package | [Staleness time model](../../decisions/0014-staleness-time-model-decision-package.md) §8 |
| Bundle | A4 |
| Type | Build |
| Status | Not Started |
| Depends on | T0014-01 |

## Scope

Implement the admission rule: serve only with valid `E`, self-consistent local applied state, satisfied age bound, and every nonzero requested index-lag bound satisfied. `max_age_ms` must be nonzero to select this mode; `max_index_lag` is optional; when nonzero, age and index bounds are conjunctive. Report rounded, nonnegative `evidence_age` as `observed_age_ms`.

## Acceptance criteria

- [ ] A request with zero/absent `max_age_ms` is rejected as invalid for `BOUNDED_STALENESS`, not treated as unlimited age.
- [ ] On proof failure (expired evidence, unsatisfiable bound), the server rejects rather than silently weakening to `STALE`.
- [ ] API/docs label the reported value "replication-evidence age," never "value age" or "data age."

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Staleness time model §8](../../decisions/0014-staleness-time-model-decision-package.md). |
