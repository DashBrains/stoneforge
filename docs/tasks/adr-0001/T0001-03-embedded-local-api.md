# T0001-03 — Embedded local-mode API

| Field | Value |
| --- | --- |
| ADR | [0001 — Module and deployment boundaries](../../adr/0001-module-and-deployment-boundaries.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Implemented |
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

## Acceptance criteria

- [x] An embedding host can start/stop a local engine in-process with no listener bound.
- [x] The data directory is exclusively locked; opening it twice is rejected.
- [x] The engine surfaces that it has no quorum/availability guarantee (status/API signal, not just documentation).
- [x] `close()` drains admission to a documented boundary and reports whether shutdown completed cleanly, per ADR 0001.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0001 and [deployment models](../../architecture/11-deployment-models.md). |
| 2026-09-01 | implementer | Implemented | `LocalEngine`/`DataDirectoryLock` added to `client-api` with `LocalEngineTest` (3/3 passing including pre-existing `ModuleBoundaryTest`). `./gradlew :client-api:test` and `./gradlew build` both pass locally. Not yet independently audited. |
