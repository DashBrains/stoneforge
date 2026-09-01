# T0016-01 — `ResourceLimitProfile` schema

| Field | Value |
| --- | --- |
| ADR | [0016 — Resource limits and admission contract](../../adr/0016-resource-limits-and-admission-contract.md) |
| Decision package | [Retention, limits, and admission](../../decisions/0007-0016-retention-limits-decision-package.md) §8 "Limit and admission protocol" |
| Bundle | A3 |
| Type | Build |
| Status | Not Started |
| Depends on | T0002-04 |

## Scope

Define the versioned `ResourceLimitProfile` committed through the metadata quorum: exact external/internal encoded-byte/count limits, measurement version, and associated feature/protocol floor. Every numeric value starts unset/prototype-only — this task builds the schema and commit path, not final numbers.

## Acceptance criteria

- [ ] Profile is a committed, versioned metadata record, not a per-node config file.
- [ ] Profile carries its own measurement version so future upgrades don't silently change what a number means.
- [ ] No numeric value in this task's implementation is advertised as a stable contract.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Retention, limits, and admission §8](../../decisions/0007-0016-retention-limits-decision-package.md). |
