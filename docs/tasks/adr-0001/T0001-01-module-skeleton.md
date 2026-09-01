# T0001-01 — Module skeleton

| Field | Value |
| --- | --- |
| ADR | [0001 — Module and deployment boundaries](../../adr/0001-module-and-deployment-boundaries.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Not Started |
| Depends on | — |

## Scope

Define the module/package boundaries for the seven logical modules ADR 0001 names — client API, range router/descriptor cache, range replica, consensus adapter, storage engine, internal transport, administration plane — as distinct packages with a defined public interface each and no cross-module type leakage. No business logic; this is the skeleton every other task builds inside.

## Acceptance criteria

- [ ] Each of the seven modules exists as a distinct package with a defined public interface/contract.
- [ ] No module imports another module's internal types outside the flow ADR 0001 specifies (client API → routing → replica; storage reached only through replica/consensus code).
- [ ] The storage engine module exposes no network-facing API.
- [ ] Build passes; a compile-only smoke test asserts the module graph matches the declared boundaries (e.g. a static import-boundary check).

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0001's module list. |
