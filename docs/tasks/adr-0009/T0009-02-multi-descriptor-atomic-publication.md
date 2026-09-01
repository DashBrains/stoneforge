# T0009-02 — Multi-descriptor atomic publication

| Field | Value |
| --- | --- |
| ADR | [0009 — Routing epoch allocation](../../adr/0009-routing-epoch-allocation.md) |
| Decision package | [Transition and routing epochs](../../decisions/0012-0009-transition-epoch-decision-package.md) §8.3 |
| Bundle | B1 |
| Type | Build |
| Status | Not Started |
| Depends on | T0009-01 |

## Scope

Support one metadata transaction publishing multiple descriptors (e.g. a split's two children) under one shared epoch, forming one atomic directory view. Clients compare `restore_epoch` first and `routing_epoch` second; within one restore epoch, larger epochs supersede smaller cached views.

## Acceptance criteria

- [ ] A multi-descriptor change set never produces a partial directory view (some descriptors published, others not).
- [ ] Client comparison logic implements the two-level (`restore_epoch` then `routing_epoch`) rule exactly.
- [ ] A matching generation may allow an older global epoch only under the existing acceptance rule, never across restore epochs.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Transition and routing epochs §8.3](../../decisions/0012-0009-transition-epoch-decision-package.md). |
