# T0001-02 — Standalone node entrypoint

| Field | Value |
| --- | --- |
| ADR | [0001 — Module and deployment boundaries](../../adr/0001-module-and-deployment-boundaries.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Implemented |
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

## Acceptance criteria

- [x] A single process starts, wires the seven modules together per T0001-01's boundaries, and shuts down cleanly on signal.
- [x] Configuration is loaded from an explicit source (file/env), not hardcoded.
- [x] Opening the same data directory from two instances is rejected, per ADR 0001/ADR 0011 (deployment models).
- [x] Startup/shutdown behavior is covered by a process-level test.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0001 and [deployment models](../../architecture/11-deployment-models.md). |
| 2026-09-01 | implementer | Implemented | `standalone-node` subproject added (`Main.kt`, `NodeConfig`, `DataDirectoryLock`, `logback.xml`) with a real-subprocess `StandaloneNodeProcessTest` (2/2 passing). `./gradlew :standalone-node:test` and `./gradlew build` both pass locally. Not yet independently audited. |
