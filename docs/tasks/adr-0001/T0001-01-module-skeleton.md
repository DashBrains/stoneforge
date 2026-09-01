# T0001-01 — Module skeleton

| Field | Value |
| --- | --- |
| ADR | [0001 — Module and deployment boundaries](../../adr/0001-module-and-deployment-boundaries.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Implemented |
| Depends on | — |

## Scope

Define the module/package boundaries for the seven logical modules ADR 0001 names — client API, range router/descriptor cache, range replica, consensus adapter, storage engine, internal transport, administration plane — as distinct packages with a defined public interface each and no cross-module type leakage. No business logic; this is the skeleton every other task builds inside.

## Implementation notes

Implemented as seven Gradle subprojects (`client-api`, `routing`, `range-replica`, `consensus-adapter`, `storage-engine`, `internal-transport`, `admin-plane`), each under `com.dashbrains.stoneforge.<module>` with a single empty marker interface. Module boundaries are enforced structurally by Gradle project dependencies (declared in each subproject's `build.gradle.kts`), not by a separate lint tool:

- `storage-engine`, `internal-transport`, `routing` — leaf modules, no project dependencies.
- `consensus-adapter` — depends on `storage-engine`, `internal-transport`.
- `range-replica` — depends on `consensus-adapter`, `storage-engine`.
- `client-api`, `admin-plane` — each depend on `routing`, `range-replica`.

This graph makes `storage-engine` unreachable from `client-api`/`routing`/`admin-plane` except through `range-replica`/`consensus-adapter`, matching ADR 0001's required flow. The root project (the existing local RocksDB benchmark) is untouched and still builds independently — it is not yet wired into this module graph; that starts at T0001-02.

## Acceptance criteria

- [x] Each of the seven modules exists as a distinct package with a defined public interface/contract.
- [x] No module imports another module's internal types outside the flow ADR 0001 specifies (client API → routing → replica; storage reached only through replica/consensus code) — enforced by Gradle project-dependency declarations.
- [x] The storage engine module exposes no network-facing API.
- [x] Build passes; a compile-only smoke test asserts the module graph matches the declared boundaries (`client-api`'s `ModuleBoundaryTest`, verified via `./gradlew :client-api:test`).

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0001's module list. |
| 2026-09-01 | implementer | Implemented | Seven Gradle subprojects created with marker interfaces and dependency graph above; `./gradlew :client-api:test` and `./gradlew :compileKotlin` (root, unaffected) both pass. Awaiting independent audit — not yet `Audited`/`Done`. |
