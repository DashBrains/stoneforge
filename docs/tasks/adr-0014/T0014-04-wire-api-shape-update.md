# T0014-04 — Wire/API shape update

| Field | Value |
| --- | --- |
| ADR | [0014 — Bounded-staleness time model](../../adr/0014-bounded-staleness-time-model.md) |
| Decision package | [Staleness time model](../../decisions/0014-staleness-time-model-decision-package.md) §8 |
| Bundle | A4 |
| Type | Build |
| Status | Not Started |
| Depends on | T0014-02, T0014-03 |

## Scope

Propose the additive presence/evidence-kind protobuf shape (optional age field or a `FreshnessEvidence` message with an explicit `kind` and evidence-commit index) needed since proto3 scalars can't represent absence, per the decision package's compatibility guidance. Rename documentation/typed metadata toward an evidence-specific name where compatible.

## Acceptance criteria

- [ ] Existing clients never infer a real-time guarantee from a missing/zero/unrecognized field.
- [ ] A future safe-time/value-age mode would require a new explicit evidence kind — this task's shape does not allow silently redefining the current one.
- [ ] Compatibility-tested against the existing `client-v1.proto` `observed_age_ms` field per the compatibility plan.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Staleness time model §8](../../decisions/0014-staleness-time-model-decision-package.md). |
