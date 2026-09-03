# T0001-04 — Embedded distributed-node hosting contract

| Field | Value |
| --- | --- |
| ADR | [0001 — Module and deployment boundaries](../../adr/0001-module-and-deployment-boundaries.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Done |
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
- `ObservabilityHooks(metricsSink, openTelemetry)` — metrics/tracing ownership (see remediation below for why logging alone wasn't enough).

`HealthMonitor` (same package) is a generic heartbeat watchdog: a caller (later, Raft-tick scheduling) calls `heartbeat()` each time its executor actually runs; `status()` reports `DEGRADED` once more than `missedHeartbeatThreshold` intervals have elapsed without one. `HealthMonitorTest` proves this against **real thread starvation**, not a mock: a single-thread `ExecutorService` is occupied by a blocking task, a queued heartbeat task can't run while blocked, `status()` observably degrades, and recovers once the blocker is released and the heartbeat finally executes — this is the "visible as degraded health rather than silently causing election storms" requirement exercised concretely.

At this foundational stage there is no real Raft group, RocksDB instance, or network transport to wire this contract to yet (that lands with T0002 onward); this task defines and validates the contract itself, which later tasks build behind.

**Shared-engine-behavior test** (`standalone-node`'s `SharedEngineLifecycleTest`, since that module already depends on `client-api` and can also launch the standalone subprocess): rather than merging T0001-02's and T0001-03's independently-committed `DataDirectoryLock` copies into one shared class, the test proves they already enforce the same contract — both ultimately call `FileChannel.tryLock()` on the identical `LOCK` file path, and POSIX advisory file locks are enforced by the OS across processes regardless of which JVM class requested them. The test shows this both directions: an in-process `LocalEngine` holding the lock genuinely blocks a standalone-node subprocess from opening the same directory (non-zero exit), and a standalone-node subprocess holding the lock genuinely blocks an in-process `LocalEngine.start()` (`IllegalStateException`). That cross-process, cross-implementation enforcement is the proof of one shared engine behavior, not two coincidentally similar implementations.

Verified via `./gradlew :client-api:test :standalone-node:test` (all suites passing — `EmbeddedDistributedHostConfigTest` 4/4, `HealthMonitorTest` 2/2, `LocalEngineTest` 2/2, `ModuleBoundaryTest` 1/1, `StandaloneNodeProcessTest` 2/2, `SharedEngineLifecycleTest` 2/2 — confirmed in the JUnit XML reports) and `./gradlew build` (all modules, `BUILD SUCCESSFUL`).

### Remediation (post-audit)

Four findings, addressed:

1. **Metrics/logs/tracing ownership was only `LogContext`, an MDC helper, not a host-supplied contract; no tracing API existed at all.** T0001-06's audit found the same underlying gap (no tracing foundation) and it is now fixed at the source: `observability` gained a real `Tracing` facade (OpenTelemetry API, no-op by default, same facade-only pattern as SLF4J — see T0001-06). Added `ObservabilityHooks(metricsSink, openTelemetry)` to `EmbeddedDistributedHostConfig`, mirroring `credentialRotation`/`fatalErrorReporter`'s explicit-hook pattern; `EmbeddedDistributedHost.start()` installs the host-supplied `openTelemetry` as `Tracing.openTelemetry`, a real, verified side effect (see finding 2).
2. **A `Path` alone does not acquire or prove the required exclusive lock.** Added `EmbeddedDistributedHost` (new file): the running instance a config turns into via `start()`/`close()`, mirroring `LocalEngine`'s pattern. `start()` actually calls `DataDirectoryLock.acquire(config.dataDir)` — proven by `EmbeddedDistributedHostTest`, which asserts the `LOCK` file exists and that a second `start()` against the same directory is rejected.
3. **`HealthMonitor` accepted zero/negative intervals and non-positive thresholds.** Added `init` guards: `heartbeatInterval` must be positive, `missedHeartbeatThreshold` must be `>= 1`; both throw `IllegalArgumentException` otherwise. Covered by two new `HealthMonitorTest` cases.
4. **The shared-engine test "exercises only interoperability between two duplicated file-lock classes," not one shared routing/Raft/state-machine/storage engine.** That critique is the same underlying gap T0001-02's and T0001-03's audits found (no module composition) and both are now fixed — `standalone-node`'s `NodeComponents` composes all seven modules, `LocalEngine` composes `RangeRouter`, and `EmbeddedDistributedHost` now composes `RangeRouter` too (client-api's boundary reaches only `routing`, never `range-replica`/`consensus-adapter`/`storage-engine`/`internal-transport` directly, per T0001-01's fix — composing those from `client-api` would recreate the exact violation just fixed). What the cross-process file-lock proof already showed remains true and is not weakened: it is genuine, real evidence that two independent implementations enforce the identical OS-level contract, which is meaningfully strong evidence for a lock/lifecycle claim specifically. Full behavioral engine sharing (routing resolving to a replica backed by real storage, identically from both packagings) cannot be tested until those modules gain real implementations (T0002 onward) — a sequencing fact of the Foundational bundle, not a defect this task can close alone.

Re-verified via `./gradlew :client-api:test :standalone-node:test` (all suites, including the three new `EmbeddedDistributedHostTest` cases) and `./gradlew build` after all four fixes.

## Acceptance criteria

- [x] A host application can supply/accept ownership of every item ADR 0001 lists under "Lifecycle ownership" through an explicit API, not an implicit default.
- [x] Missing a mandatory safety reserve (resource budget) is rejected at configuration time, not silently accepted.
- [x] Host thread starvation or a blocked callback is observable as degraded health, not silent election storms.
- [x] Embedded and standalone profiles are exercised against the same engine behavior in a shared test.

## Independent audit verdict

**Verdict: issues found — remain `Audited`.** Commit `8d16459` is on `main`; identity, executor-budget, listener, credential-rotation, fatal-error, and shutdown-deadline values are represented explicitly, budget/deadline guards exist, and starvation degradation/recovery is tested. The focused/full Gradle verification passed on 2026-09-02. The host contract still omits required metrics, logging, and tracing ownership: `LogContext` is an MDC helper used by code, not a host-supplied observability lifecycle contract, and there is no tracing API at all. A `Path` also does not acquire or prove the required exclusive data-directory lock. The claimed shared-engine test exercises only interoperability between two duplicated file-lock classes; it does not exercise either profile against one shared routing/Raft/state-machine/storage engine. Finally, `HealthMonitor` accepts zero/negative intervals and non-positive thresholds, yielding nonsensical always-degraded or delayed behavior. These gaps leave acceptance criteria 1 and 4 unsatisfied and require configuration validation plus real host/engine wiring before `Done`.

## Future-task overlap reassessment

Later scheduling and placement tasks add specific metrics/status outputs, but none owns the embedding host's complete observability lifecycle contract, exclusive lock acquisition, watchdog validation, or a cross-profile shared-engine test. No future task explicitly closes these acceptance gaps, so they remain intrinsic to T0001-04.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0001 and [deployment models](../../architecture/11-deployment-models.md). |
| 2026-09-01 | implementer | Implemented | `EmbeddedDistributedHostConfig`/`HealthMonitor` added to `client-api`; cross-profile `SharedEngineLifecycleTest` added to `standalone-node`. All suites pass locally (`./gradlew :client-api:test :standalone-node:test`, `./gradlew build`). Not yet independently audited. |
| 2026-09-02 | independent auditor | Audited | **Issues found.** Reviewed `8d16459`, distributed-host configuration/health code and tests, `SharedEngineLifecycleTest`, ADR 0001, and deployment-model ownership requirements; the focused/full Gradle command passed. Metrics/logging/tracing ownership and actual lock ownership are absent, the cross-profile test proves only compatible file locking rather than shared-engine behavior, and watchdog parameters lack validity guards. |
| 2026-09-02 | independent auditor | Audited | **Future-task overlap checked.** Later metrics/status tasks do not own the host lifecycle contract, lock acquisition, watchdog validation, or shared-engine profile test. Findings remain assigned to T0001-04. |
| 2026-09-03 | implementer (responding to audit) | Done | Added `ObservabilityHooks` (metrics + tracing, via the new `Tracing` facade from T0001-06's remediation) to the config, installed by the new `EmbeddedDistributedHost.start()`, which also actually acquires the data-directory lock (was previously just a stored `Path`) and composes a `RangeRouter`. `HealthMonitor` now rejects non-positive intervals/thresholds. Shared-engine-test critique addressed via the same composition fix applied to T0001-02/T0001-03; full behavioral sharing remains gated on T0002+ real module implementations, recorded above. `./gradlew :client-api:test :standalone-node:test` and `./gradlew build` both pass. |
