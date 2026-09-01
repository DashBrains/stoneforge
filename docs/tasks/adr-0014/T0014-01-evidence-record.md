# T0014-01 — Evidence record

| Field | Value |
| --- | --- |
| ADR | [0014 — Bounded-staleness time model](../../adr/0014-bounded-staleness-time-model.md) |
| Decision package | [Staleness time model](../../decisions/0014-staleness-time-model-decision-package.md) §8 "Evidence and admission model" |
| Bundle | A4 |
| Type | Build |
| Status | Not Started |
| Depends on | T0003-01, T0005-02 |

## Scope

Implement the per-replica qualifying-evidence record `E`: established when an assigned replica receives authenticated Raft leader/commit evidence for the current descriptor/term, capturing local monotonic receipt instant plus committed index/term. Invalidate on descriptor-assignment change, restart, snapshot install, or superseded leader/term.

## Acceptance criteria

- [ ] `evidence_age = now - E.receipt_monotonic` uses only local monotonic time, never a cross-node timestamp comparison.
- [ ] Evidence is invalidated on every trigger ADR 0014's model names, verified by a targeted test per trigger.
- [ ] No evidence record survives a restart (must be reacquired from live traffic).

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Staleness time model §8](../../decisions/0014-staleness-time-model-decision-package.md). |
