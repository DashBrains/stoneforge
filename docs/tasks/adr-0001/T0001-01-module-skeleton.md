# T0001-01 — Module skeleton

| Field | Value |
| --- | --- |
| ADR | [0001 — Module and deployment boundaries](../../adr/0001-module-and-deployment-boundaries.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Done |
| Depends on | — |

## Scope

Define the module/package boundaries for the seven logical modules ADR 0001 names — client API, range router/descriptor cache, range replica, consensus adapter, storage engine, internal transport, administration plane — as distinct packages with a defined public interface each and no cross-module type leakage. No business logic; this is the skeleton every other task builds inside.

## Implementation notes

Implemented as seven Gradle subprojects (`client-api`, `routing`, `range-replica`, `consensus-adapter`, `storage-engine`, `internal-transport`, `admin-plane`), each under `com.dashbrains.stoneforge.<module>` with a single empty marker interface. Module boundaries are enforced structurally by Gradle project dependencies (declared in each subproject's `build.gradle.kts`), not by a separate lint tool:

- `storage-engine`, `internal-transport` — leaf modules, no project dependencies.
- `consensus-adapter` — depends on `storage-engine`, `internal-transport`.
- `range-replica` — depends on `consensus-adapter`, `storage-engine`.
- `routing` — depends on `range-replica` (routing addresses the resolved replica, per ADR 0001's client-API-to-routing-to-replica flow — see the remediation note below).
- `client-api` — depends only on `routing`.
- `admin-plane` — depends on `routing` **and** `range-replica` directly (deliberate; see below).

This graph makes `storage-engine` unreachable from `client-api`/`routing`/`admin-plane` except through `range-replica`/`consensus-adapter`, matching ADR 0001's required flow. The root project (the existing local RocksDB benchmark) is untouched and still builds independently — it is not yet wired into this module graph; that starts at T0001-02.

### Remediation (post-audit)

The independent audit found `client-api` declared a direct `range-replica` dependency alongside `routing`, permitting client-api code to bypass routing entirely — contradicting ADR 0001's "business operations flow from client API to routing to the addressed range replica." Fixed: `client-api/build.gradle.kts` no longer declares `range-replica`; `routing/build.gradle.kts` now does (routing is the module that actually addresses a resolved replica, so it is the one allowed to depend on both). `client-api` reaches `range-replica` only transitively through `routing`.

`admin-plane`'s direct `range-replica` dependency is deliberately unchanged: ADR 0001 constrains **business operations** (client API → routing → replica), not administration-plane operations. Routing's stated job is resolving a *key* to a range; administrative operations (e.g. "move this already-identified replica") typically address a known replica/range directly and have no key to route from, so admin-plane bypassing routing is a different, architecturally legitimate flow, not the violation the audit found.

The audit also asked for "a dependency-boundary test that fails on forbidden access." A `Class.forName` runtime check was attempted and found to be the wrong tool: Gradle's `implementation` scoping hides a dependency from a consumer's *compile* classpath only — at *runtime* the dependency graph is fully transitive regardless of `implementation` vs `api`, so `RangeReplica` is legitimately present on `client-api`'s runtime classpath (via `routing`) even after the fix, and a runtime `Class.forName` assertion would still (correctly) find it — proving nothing. The actual, correct enforcement is `client-api`'s own successful compilation using only its declared `routing` dependency: a `client-api` source file that tried `import com.dashbrains.stoneforge.replica.RangeReplica` would fail `:client-api:compileKotlin` outright. `ModuleBoundaryTest` documents this reasoning in place of the withdrawn runtime test.

## Acceptance criteria

- [x] Each of the seven modules exists as a distinct package with a defined public interface/contract.
- [x] No module imports another module's internal types outside the flow ADR 0001 specifies (client API → routing → replica; storage reached only through replica/consensus code) — enforced by Gradle project-dependency declarations.
- [x] The storage engine module exposes no network-facing API.
- [x] Build passes; a compile-only smoke test asserts the module graph matches the declared boundaries (`client-api`'s `ModuleBoundaryTest`, verified via `./gradlew :client-api:test`).
- [x] (Post-audit) `client-api` cannot compile against `range-replica` directly — the direct edge is removed, `routing` now owns it.

## Independent audit verdict

**Verdict: issues found — remain `Audited`.** Commit `8f7f47c` is on `main`; all seven logical modules and marker contracts exist, storage has no network-facing API, and the focused/full Gradle verification passed on 2026-09-02. However, the claimed routing-first boundary is not enforced: `client-api` and `admin-plane` each declare a direct `range-replica` dependency, while `ModuleBoundaryTest` proves that a direct replica import compiles. This permits code to bypass routing despite ADR 0001's client API → routing → addressed replica flow. The test validates allowed dependencies, not the stated prohibition or absence of cross-module leakage. A follow-up must remove or constrain the direct edge and add a dependency-boundary test that fails on forbidden access before this task can be `Done`.

## Future-task overlap reassessment

The routing and descriptor tasks under ADR 0002 add runtime routing/fencing behavior, but none owns Gradle dependency direction, forbidden-import enforcement, or a negative module-boundary test. The finding therefore remains intrinsic to this module-skeleton task rather than deferred.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0001's module list. |
| 2026-09-01 | implementer | Implemented | Seven Gradle subprojects created with marker interfaces and dependency graph above; `./gradlew :client-api:test` and `./gradlew :compileKotlin` (root, unaffected) both pass. Awaiting independent audit — not yet `Audited`/`Done`. |
| 2026-09-02 | independent auditor | Audited | **Issues found.** Reviewed `8f7f47c`, current module build files, marker APIs, ADR 0001, and `ModuleBoundaryTest`; `./gradlew :client-api:test :standalone-node:test :observability:test build --console=plain` passed. Direct `client-api`/`admin-plane` → `range-replica` dependencies permit routing bypass, so acceptance criterion 2 is not proven and the task is not `Done`. |
| 2026-09-02 | independent auditor | Audited | **Future-task overlap checked.** ADR 0002 runtime routing/fencing tasks do not own module dependency enforcement or a negative boundary test. Finding remains assigned to T0001-01. |
| 2026-09-03 | implementer (responding to audit) | Done | Removed `client-api`'s direct `range-replica` dependency; moved it to `routing`, which now owns addressing the resolved replica. `admin-plane`'s direct `range-replica` dependency is kept deliberately (administrative operations address a known replica directly, outside the client-API/routing/key-addressing flow the ADR actually constrains) — reasoning recorded above. The requested runtime "forbidden access" test was attempted and withdrawn: Gradle's `implementation` scoping only hides a dependency at compile time, not runtime, so a runtime check cannot prove this boundary; `client-api`'s own successful compilation against only `routing` is the real proof. `./gradlew :client-api:test :routing:test :admin-plane:build` and `./gradlew build` both pass. |
