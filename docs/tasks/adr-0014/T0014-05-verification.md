# T0014-05 — Verification (STM-P0-01…08)

| Field | Value |
| --- | --- |
| ADR | [0014 — Bounded-staleness time model](../../adr/0014-bounded-staleness-time-model.md) |
| Decision package | [Staleness time model](../../decisions/0014-staleness-time-model-decision-package.md) §11 |
| Bundle | A4 |
| Type | Verification |
| Status | Not Started |
| Depends on | T0014-01, T0014-02, T0014-03, T0014-04 |

## Scope

Implement and execute `STM-P0-01` through `STM-P0-08`: evidence-age accuracy, `STALE` metadata presence rules, delay/partition/apply-lag behavior, restart/leadership-change invalidation, mixed-version compatibility, and concurrent-mode-isolation checks.

## Acceptance criteria

- [ ] Every row executed with retained monotonic event traces, leader-term/configuration/descriptor records, and evidence records.
- [ ] `STM-P0-08` specifically confirms `LINEARIZABLE` remains ReadIndex/quorum-based and unaffected by this mode's mechanism.
- [ ] Results recorded in ADR 0014's evidence ledger.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Staleness time model §11](../../decisions/0014-staleness-time-model-decision-package.md). |
