# T0016-02 — Ingress admission enforcement

| Field | Value |
| --- | --- |
| ADR | [0016 — Resource limits and admission contract](../../adr/0016-resource-limits-and-admission-contract.md) |
| Decision package | [Retention, limits, and admission](../../decisions/0007-0016-retention-limits-decision-package.md) §8 |
| Bundle | A3 |
| Type | Build |
| Status | Not Started |
| Depends on | T0016-01 |

## Scope

Enforce a fixed parser/allocation safety ceiling before length-driven allocation; enforce encoded request/field/operation-count/aggregate command limits at ingress before proposal; recheck canonical Raft-entry bytes before append; bound peer envelopes/control messages and snapshot chunks before allocation; enforce response/page byte limits while building scans.

## Acceptance criteria

- [ ] No client-controlled input can cause an unbounded decoded object, Raft entry, response, snapshot chunk, or peer envelope.
- [ ] A batch/scan cannot evade a total-byte limit using many individually valid fields (matches ADR 0016's required invariant).
- [ ] Every check happens before proposal or unbounded allocation, not after.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Retention, limits, and admission §8](../../decisions/0007-0016-retention-limits-decision-package.md). |
