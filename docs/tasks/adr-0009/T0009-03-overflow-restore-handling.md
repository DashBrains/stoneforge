# T0009-03 — Overflow/restore handling

| Field | Value |
| --- | --- |
| ADR | [0009 — Routing epoch allocation](../../adr/0009-routing-epoch-allocation.md) |
| Decision package | [Transition and routing epochs](../../decisions/0012-0009-transition-epoch-decision-package.md) §8.3 |
| Bundle | B1 |
| Type | Build |
| Status | Not Started |
| Depends on | T0009-01 |

## Scope

Implement `uint64` exhaustion handling: at exhaustion minus a reserved operational margin, allocator writes fail closed with an administrative `EPOCH_EXHAUSTED` condition — never wraps. Implement restore-epoch integration: a restore creates a new restore epoch and refuses stale prior-epoch routes.

## Acceptance criteria

- [ ] Simulated near-exhaustion produces a controlled `EPOCH_EXHAUSTED` stop, never a silent wraparound.
- [ ] Post-restore, routes carrying a pre-restore `restore_epoch` fail closed.
- [ ] Covered by `P0-TR-07`.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Transition and routing epochs §8.3](../../decisions/0012-0009-transition-epoch-decision-package.md). |
