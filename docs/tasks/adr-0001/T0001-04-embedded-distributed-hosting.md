# T0001-04 — Embedded distributed-node hosting contract

| Field | Value |
| --- | --- |
| ADR | [0001 — Module and deployment boundaries](../../adr/0001-module-and-deployment-boundaries.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Implemented |
| Depends on | T0001-01 |

## Scope

Define and implement the lifecycle-ownership contract an embedding host must fulfill to run a full distributed node in-process: stable node/cluster identity, exclusive data-directory lock, executor/thread budgets, network listeners, credential/certificate rotation callbacks, metrics/logs/tracing hooks, and graceful shutdown deadlines, per ADR 0001 and [deployment models](../../architecture/11-deployment-models.md).

## Implementation notes

`EmbeddedDistributedHostConfig` (`client-api`, `com.dashbrains.stoneforge.clientapi.distributed`) is the explicit contract: every lifecycle-ownership item ADR 0001 lists is a required constructor argument, so there is no implicit default that silently grants ownership a host never explicitly accepted.

- `NodeIdentity(nodeId, clusterId)` — stable identity.
- `dataDir: Path` — the same exclusive-lock contract T0001-02/T0001-03 already implement (this task does not re-implement locking; it names the requirement and proves cross-profile consistency, see below).
- `ExecutorBudgets` — one thread-count field per Raft-adjacent responsibility (Raft ticks, apply, snapshots, compaction coordination, RPC); its `init` block rejects any budget below a minimum safety reserve (1 thread) with `IllegalArgumentException` naming the offending field, satisfying "reject configurations that omit mandatory safety reserves" at configuration time rather than silently defaulting to zero.
- `NetworkListeners(peerAddress, clientAddress)` — the host-supplied/enabled transport addresses.
- `CredentialRotationCallback` / `FatalErrorReporter` — functional-interface hooks the host implements.
- `ShutdownDeadline` — rejects a non-positive duration.
- Metrics/logs/tracing are satisfied through `observability`'s existing `LogContext` (every module already carries it) rather than a duplicate hook on this class.

`HealthMonitor` (same package) is a generic heartbeat watchdog: a caller (later, Raft-tick scheduling) calls `heartbeat()` each time its executor actually runs; `status()` reports `DEGRADED` once more than `missedHeartbeatThreshold` intervals have elapsed without one. `HealthMonitorTest` proves this against **real thread starvation**, not a mock: a single-thread `ExecutorService` is occupied by a blocking task, a queued heartbeat task can't run while blocked, `status()` observably degrades, and recovers once the blocker is released and the heartbeat finally executes — this is the "visible as degraded health rather than silently causing election storms" requirement exercised concretely.

At this foundational stage there is no real Raft group, RocksDB instance, or network transport to wire this contract to yet (that lands with T0002 onward); this task defines and validates the contract itself, which later tasks build behind.

**Shared-engine-behavior test** (`standalone-node`'s `SharedEngineLifecycleTest`, since that module already depends on `client-api` and can also launch the standalone subprocess): rather than merging T0001-02's and T0001-03's independently-committed `DataDirectoryLock` copies into one shared class, the test proves they already enforce the same contract — both ultimately call `FileChannel.tryLock()` on the identical `LOCK` file path, and POSIX advisory file locks are enforced by the OS across processes regardless of which JVM class requested them. The test shows this both directions: an in-process `LocalEngine` holding the lock genuinely blocks a standalone-node subprocess from opening the same directory (non-zero exit), and a standalone-node subprocess holding the lock genuinely blocks an in-process `LocalEngine.start()` (`IllegalStateException`). That cross-process, cross-implementation enforcement is the proof of one shared engine behavior, not two coincidentally similar implementations.

Verified via `./gradlew :client-api:test :standalone-node:test` (all suites passing — `EmbeddedDistributedHostConfigTest` 4/4, `HealthMonitorTest` 2/2, `LocalEngineTest` 2/2, `ModuleBoundaryTest` 1/1, `StandaloneNodeProcessTest` 2/2, `SharedEngineLifecycleTest` 2/2 — confirmed in the JUnit XML reports) and `./gradlew build` (all modules, `BUILD SUCCESSFUL`).

## Acceptance criteria

- [x] A host application can supply/accept ownership of every item ADR 0001 lists under "Lifecycle ownership" through an explicit API, not an implicit default.
- [x] Missing a mandatory safety reserve (resource budget) is rejected at configuration time, not silently accepted.
- [x] Host thread starvation or a blocked callback is observable as degraded health, not silent election storms.
- [x] Embedded and standalone profiles are exercised against the same engine behavior in a shared test.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0001 and [deployment models](../../architecture/11-deployment-models.md). |
| 2026-09-01 | implementer | Implemented | `EmbeddedDistributedHostConfig`/`HealthMonitor` added to `client-api`; cross-profile `SharedEngineLifecycleTest` added to `standalone-node`. All suites pass locally (`./gradlew :client-api:test :standalone-node:test`, `./gradlew build`). Not yet independently audited. |
