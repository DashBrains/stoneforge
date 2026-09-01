# T0016-06 — Mixed-version compatible effective limit

| Field | Value |
| --- | --- |
| ADR | [0016 — Resource limits and admission contract](../../adr/0016-resource-limits-and-admission-contract.md) |
| Decision package | [Retention, limits, and admission](../../decisions/0007-0016-retention-limits-decision-package.md) §8 |
| Bundle | A3 |
| Type | Build |
| Status | Not Started |
| Depends on | T0016-01 |

## Scope

Compute the effective limit during a mixed-version rollout as the lowest decodable, persistable, applicable limit among eligible voters and required recovery tooling, so no participant can commit data another eligible participant can't safely process.

## Acceptance criteria

- [ ] A limit change never makes previously committed state unrecoverable.
- [ ] Mixed N/N+1 clusters converge on the stricter of the two profiles until finalized.
- [ ] Covered by `RLP-P0-07` and `RLP-P0-12`.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Retention, limits, and admission §8](../../decisions/0007-0016-retention-limits-decision-package.md). |
