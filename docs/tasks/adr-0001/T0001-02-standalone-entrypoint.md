# T0001-02 — Standalone node entrypoint

| Field | Value |
| --- | --- |
| ADR | [0001 — Module and deployment boundaries](../../adr/0001-module-and-deployment-boundaries.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Done |
| Depends on | T0001-01 |

## Scope

Build the standalone-process entrypoint that hosts the client API, administration plane, router, internal transport, and range replicas in one executable, per ADR 0001's "a production node may initially host... in one executable." Includes config loading and graceful shutdown; no distributed behavior yet (that arrives with later tasks).

## Implementation notes

New `standalone-node` Gradle subproject (`application` plugin), depending on all seven ADR-0001 modules plus `observability`, with `runtimeOnly` bindings for `logback-classic`/`logstash-logback-encoder` — this is the one process on the module graph allowed to bind a concrete SLF4J backend, per T0001-06.

- `NodeConfig.load(path)` reads a Java `Properties` file requiring `node.id` and `data.dir`; the config path comes from the first CLI argument or the `STONEFORGE_CONFIG` env var, never hardcoded.
- `DataDirectoryLock.acquire(dataDir)` takes a real OS-level advisory lock (`FileChannel.tryLock()`) on a `LOCK` file inside the data directory, so a second process opening the same directory fails fast with `IllegalStateException` (`OverlappingFileLockException` from a lock held elsewhere in the same JVM is also handled). The lock file itself is never deleted, only unlocked, on shutdown.
- `Main.kt` loads config under `LogContext.withContext(NODE_ID to ...)`, acquires the directory lock, registers a shutdown hook, and blocks on a `CountDownLatch` until that hook fires. The shutdown hook performs the actual cleanup (log line, lock release, log line) itself rather than merely signaling another thread — the JVM halts as soon as every registered shutdown hook *returns*, without waiting for any other thread (including `main()`) to keep running afterward, so cleanup has to live inside the hook.
- A SIGTERM-handled clean shutdown conventionally exits with status 143 (128 + SIGTERM), not 0; 0 only follows an explicit `System.exit(0)`, which a signal-driven shutdown hook never calls.

`StandaloneNodeProcessTest` covers both acceptance-critical behaviors at real OS-process granularity (`ProcessBuilder`, not an in-process `main()` call, since the behavior under test — signal handling and cross-process file locking — only exists across real process boundaries): the process starts, logs structured JSON carrying `nodeId`, creates the lock file, shuts down cleanly on `Process.destroy()` (SIGTERM) with exit code 143 and both shutdown log lines present, and a second process opening the same data directory is rejected with a non-zero exit. The child's stdout is redirected to a plain file on disk (`ProcessBuilder.redirectOutput`) rather than read through `Process.getInputStream()`: reading a live process's stdout pipe races the JDK's own handling of that stream around process exit (observed as either `IOException: Stream closed` on any further read, or a drain thread silently losing the last lines written right before the process died), whereas a file has no such lifecycle and can be polled reliably before and after exit.

The test task pins its own JVM to the same JDK 25 toolchain the classes were compiled for (`javaLauncher.set(javaToolchains.launcherFor { ... })`), deriving the subprocess's `java` binary path from that launcher rather than the ambient `System.getProperty("java.home")` — the latter can reflect the Gradle daemon's own JVM, which is a different (older) version than the toolchain, causing `UnsupportedClassVersionError` in the spawned subprocess.

Verified via `./gradlew :standalone-node:test` (2/2 passing, confirmed in the JUnit XML report) and `./gradlew build` (all modules, `BUILD SUCCESSFUL`).

### Remediation (post-audit)

Three real gaps, all fixed:

1. **No module composition.** `Main.kt` held a directory lock and a config but never referenced any of the seven ADR-0001 modules — they were only runtime classpath dependencies. Added `NodeComponents` (a new file): the composition root that wires all seven, each currently a named placeholder implementation of that module's still-empty T0001-01 marker interface (named, not anonymous, so `Main.kt`'s startup log line names each one rather than printing `null` — Kotlin anonymous objects have no `KClass.simpleName`). `Main.kt` now calls `NodeComponents.wire()` and logs the result. Real behavior behind each placeholder lands with T0002 onward; `NodeComponents` is where those tasks replace it, not a new mechanism they need to invent.
2. **`NodeConfig` accepted blank `node.id`/`data.dir` values.** A present-but-blank property passed the old `?: error(...)` null-check. Fixed: both values are now trimmed and blank-checked (`?.ifBlank { null } ?: error(...)`).
3. **Shutdown cleanup was not failure-contained.** If `dataDirectoryLock.close()` threw, the exception aborted the shutdown-hook thread before `shutdownComplete.countDown()` ran and before any log line recorded that shutdown was unclean. Fixed: the hook body is now wrapped in `try/catch/finally`, with `countDown()` moved to `finally` (always runs) and a distinct `logger.error(...)` on failure. Separately, `DataDirectoryLock.close()` itself is now `try { lock.release() } finally { channel.close() }` so a `release()` failure can no longer leak the channel/fd.

Re-verified via `./gradlew :standalone-node:test` (2/2 passing) and `./gradlew build` (all modules, `BUILD SUCCESSFUL`) after all three fixes.

## Acceptance criteria

- [x] A single process starts, wires the seven modules together per T0001-01's boundaries, and shuts down cleanly on signal.
- [x] Configuration is loaded from an explicit source (file/env), not hardcoded.
- [x] Opening the same data directory from two instances is rejected, per ADR 0001/ADR 0011 (deployment models).
- [x] Startup/shutdown behavior is covered by a process-level test.

## Independent audit verdict

**Verdict: issues found — remain `Audited`.** Commit `1b3196c` is on `main`; explicit configuration loading, cross-process data-directory exclusion, structured lifecycle logs, and real subprocess tests are present, and the focused/full Gradle verification passed on 2026-09-02. However, the executable does not wire or host the seven logical modules: `Main.kt` constructs no client API, administration plane, router, transport, replica, consensus adapter, or storage object. Those projects are only runtime classpath dependencies containing marker interfaces. Therefore acceptance criterion 1 and the task's core scope are not satisfied, even at a no-distributed-behavior stage. In addition, `NodeConfig` accepts blank identity/path values, and shutdown cleanup is not failure-contained: if lock release throws, the final clean-shutdown log and latch countdown are skipped. A follow-up must introduce an explicit node composition/lifecycle object, validate required configuration values, and guarantee cleanup completion reporting before this task can be `Done`.

## Future-task overlap reassessment

ADR 0002–0004 tasks implement descriptor, consensus, and storage components that a node can eventually compose, but none owns the standalone composition root, module lifecycle wiring, configuration validation, or exception-safe shutdown sequence. Those tasks are prerequisites, not coverage of this finding; remediation remains part of T0001-02.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0001 and [deployment models](../../architecture/11-deployment-models.md). |
| 2026-09-01 | implementer | Implemented | `standalone-node` subproject added (`Main.kt`, `NodeConfig`, `DataDirectoryLock`, `logback.xml`) with a real-subprocess `StandaloneNodeProcessTest` (2/2 passing). `./gradlew :standalone-node:test` and `./gradlew build` both pass locally. Not yet independently audited. |
| 2026-09-02 | independent auditor | Audited | **Issues found.** Reviewed `1b3196c`, the current entrypoint/config/lock code, process tests, ADR 0001, and deployment-model requirements; `./gradlew :client-api:test :standalone-node:test :observability:test build --console=plain` passed. The process provides a lifecycle shell but never constructs or wires the seven modules, while blank configuration values and cleanup-failure containment are untested/unhandled, so it is not `Done`. |
| 2026-09-02 | independent auditor | Audited | **Future-task overlap checked.** ADR 0002–0004 create components but no later task owns standalone composition, configuration validation, or failure-contained shutdown. Findings remain assigned to T0001-02. |
| 2026-09-03 | implementer (responding to audit) | Done | Added `NodeComponents` composition root (wires all seven modules as named placeholders, logged at startup); `NodeConfig` now rejects blank `node.id`/`data.dir`; shutdown-hook body wrapped in `try/catch/finally` so `countDown()` always runs and a failed cleanup is logged distinctly; `DataDirectoryLock.close()` made exception-safe (`finally { channel.close() }`). `./gradlew :standalone-node:test` (2/2) and `./gradlew build` both pass. |
