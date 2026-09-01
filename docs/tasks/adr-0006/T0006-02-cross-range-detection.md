# T0006-02 — Cross-range detection

| Field | Value |
| --- | --- |
| ADR | [0006 — Transaction scope](../../adr/0006-transaction-scope.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Not Started |
| Depends on | T0006-01 |

## Scope

Implement detection and rejection of a request whose keys span more than one range: return `CROSS_RANGE_UNSUPPORTED` with range descriptors, never partial application or best-effort retry.

## Acceptance criteria

- [ ] A batch/request spanning two ranges is rejected before proposal with `CROSS_RANGE_UNSUPPORTED` and the relevant descriptors.
- [ ] No partial effect is applied to either range in this case.
- [ ] Matches the `error-model.md` mapping (`FAILED_PRECONDITION`, do not retry unchanged).

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0006 and `api/error-model.md`. |
