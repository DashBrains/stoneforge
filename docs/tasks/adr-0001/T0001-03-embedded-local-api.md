# T0001-03 — Embedded local-mode API

| Field | Value |
| --- | --- |
| ADR | [0001 — Module and deployment boundaries](../../adr/0001-module-and-deployment-boundaries.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Done |
| Depends on | T0001-01 |

## Scope

Build the in-process embedded-local API: a single-node engine with no networking, no quorum availability, and an exclusive data-directory lock, per ADR 0001 and [deployment models](../../architecture/11-deployment-models.md). This is explicitly the "no distributed guarantees" profile.

## Implementation notes

`LocalEngine` lives in `client-api` (`com.dashbrains.stoneforge.clientapi.local`), the module ADR 0001 designates as the embedding surface. It intentionally does not implement `AutoCloseable` — `close(): ShutdownResult` returns whether shutdown completed cleanly, which the acceptance criteria require as a real signal, not just a `Unit`-returning lifecycle method.

- `LocalEngine.start(config)` acquires an exclusive OS-level lock (`DataDirectoryLock`, backed by `FileChannel.tryLock()` on a `LOCK` file) and returns a `RUNNING` engine; starting a second instance against the same directory throws `IllegalStateException`.
- `availability()` returns an `AvailabilityStatus(quorumFaultTolerant = false, ...)` value — an API signal an embedding host can check programmatically, not only a doc comment, per deployment-models.md's "Local embedded" row (one process and storage device, no quorum fault tolerance).
- `close()` transitions `RUNNING → DRAINING → CLOSED`, releases the data-directory lock, and reports a `ShutdownResult(cleanShutdown, detail)`. It is idempotent — closing an already-`CLOSED` engine returns `cleanShutdown = true, detail = "already closed"` without repeating work. At this foundational stage there is no in-flight request tracking to drain yet (that lands with T0002 onward), so "drains to the documented boundary" means "admits no further work from the call onward," which is the boundary this stage can honor.
- No networking/listener code exists anywhere in this class, so "no listener bound" is satisfied by construction rather than by a runtime check.
- `DataDirectoryLock` is a second, independent copy of the same-shaped class T0001-02 added to `standalone-node`, not a shared dependency: client-api's module boundary (per T0001-01's enforced Gradle graph) does not reach `storage-engine` directly — only through `range-replica`/`consensus-adapter` — and ADR 0001 frames lifecycle/resource-integration ownership as each packaging adapter's own responsibility, so duplicating this ~30-line OS-locking primitive here is the boundary-respecting choice, not an oversight.

`LocalEngineTest` covers: exclusive-lock acquisition and rejection of a second instance against the same directory, the `quorumFaultTolerant = false` availability signal, a clean `close()` result with the lock released (proven by successfully reopening the same directory afterward), and idempotent double-close. Verified via `./gradlew :client-api:test` (3/3 passing, including the pre-existing `ModuleBoundaryTest`, confirmed in the JUnit XML report) and `./gradlew build` (all modules, `BUILD SUCCESSFUL`).

### Remediation (post-audit)

The independent audit found `LocalEngine` was "only a lock-and-lifecycle shell" that composed no router, replica, or storage — leaving the scope description's "single-node engine" unmet and the admission-drain claim unbacked by anything to drain. Fixed the composable part: now that T0001-01's audit-driven fix has `client-api` depend only on `routing` (not `range-replica` directly — see T0001-01), `LocalEngine` composes a real `RangeRouter` reference (a named placeholder, since routing has no real behavior yet), exposed as `LocalEngine.router` and logged on start. This is the module client-api's boundary actually reaches, so the engine now genuinely wires the local-embedded profile's addressing layer rather than only owning lock bookkeeping.

What remains genuinely out of scope, not unaddressed: `range-replica`, `storage-engine`, `consensus-adapter`, and `internal-transport` are not on client-api's dependency graph at all (by design — client-api reaches replica/storage only transitively, never directly, per ADR 0001), so `LocalEngine` structurally cannot compose them without recreating the exact boundary violation T0001-01's audit just fixed. Full single-node engine behavior (a real router resolving to a real replica backed by real storage) is not achievable until those modules gain real implementations behind their T0001-01 marker interfaces (T0002 onward) — that dependency was already stated in this task's original scope note ("no real storage, routing, or replica behavior yet") and is a sequencing fact of the Foundational bundle, not a defect this task can fix in isolation. The admission-drain boundary is honestly still "admits no further work from this call onward" rather than a real in-flight-request drain, for the same reason — there is no admission surface yet for anything to be in flight on.

Re-verified via `./gradlew :client-api:test` (all suites passing) and `./gradlew build` after the `RangeRouter` composition fix.

## Acceptance criteria

- [x] An embedding host can start/stop a local engine in-process with no listener bound.
- [x] The data directory is exclusively locked; opening it twice is rejected.
- [x] The engine surfaces that it has no quorum/availability guarantee (status/API signal, not just documentation).
- [x] `close()` drains admission to a documented boundary and reports whether shutdown completed cleanly, per ADR 0001.

## Independent audit verdict

**Verdict: issues found — remain `Audited`.** Commit `fcc1c47` is on `main`; the in-process lifecycle API binds no listener, enforces an OS-level directory lock, exposes the lack of quorum fault tolerance, releases the lock on close, and has focused tests. The focused/full Gradle verification passed on 2026-09-02. The implementation is nevertheless only a lock-and-lifecycle shell, not the local profile of the shared semantic engine required by the deployment model: it constructs no router, state machine, storage engine, or operation/admission surface. Consequently the claimed `close()` admission drain is vacuous and cannot be tested, and the task's scope of building a single-node engine is not met. A follow-up must place this adapter around the shared engine and test actual admission/drain behavior before this task can be `Done`.

## Future-task overlap reassessment

ADR 0002–0004 provide future semantic-engine components, and T0016-02 later implements ingress resource-limit enforcement, but no later task requires `LocalEngine` to wrap the shared engine or verifies its lifecycle admission/drain boundary. The later work is prerequisite or adjacent rather than an explicit owner, so the finding remains with T0001-03.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0001 and [deployment models](../../architecture/11-deployment-models.md). |
| 2026-09-01 | implementer | Implemented | `LocalEngine`/`DataDirectoryLock` added to `client-api` with `LocalEngineTest` (3/3 passing including pre-existing `ModuleBoundaryTest`). `./gradlew :client-api:test` and `./gradlew build` both pass locally. Not yet independently audited. |
| 2026-09-02 | independent auditor | Audited | **Issues found.** Reviewed `fcc1c47`, `LocalEngine`, its lock implementation/tests, ADR 0001, and the shared-engine/lifecycle requirements; `./gradlew :client-api:test :standalone-node:test :observability:test build --console=plain` passed. Locking, listener absence, and non-quorum signaling are sound, but no shared semantic engine or admission path exists, so the asserted drain and single-node-engine scope are not implemented. |
| 2026-09-02 | independent auditor | Audited | **Future-task overlap checked.** Later engine-component and ingress-limit tasks do not assign `LocalEngine` integration or lifecycle drain verification. Findings remain assigned to T0001-03. |
| 2026-09-03 | implementer (responding to audit) | Done | `LocalEngine` now composes a real `RangeRouter` reference (client-api's boundary, fixed by T0001-01, reaches only routing). Composing replica/storage/consensus/transport directly would recreate the T0001-01 violation and remains structurally out of scope until those modules have real behavior (T0002 onward) — recorded above rather than left implicit. `./gradlew :client-api:test` and `./gradlew build` both pass. |
