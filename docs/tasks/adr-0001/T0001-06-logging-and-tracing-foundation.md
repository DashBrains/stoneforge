# T0001-06 — Logging and tracing foundation

| Field | Value |
| --- | --- |
| ADR | [0001 — Module and deployment boundaries](../../adr/0001-module-and-deployment-boundaries.md) |
| Decision package | — (Accepted ADR, no Gate-A package; added as standing engineering policy 2026-09-01) |
| Bundle | Foundational |
| Type | Build |
| Status | Implemented |
| Depends on | T0001-01 |

## Scope

Establish the shared structured-logging and tracing convention every later task builds on: a common logging facade dependency available to every module, a baseline structured (not plain-text-only) log format, and the cardinality/redaction rules already required by the architecture (no secrets, credentials, or unbounded-cardinality labels — range IDs, keys, principals, and certificate subjects need explicit, deliberate handling, per [security and transport](../../architecture/09-security-and-transport.md) and [operations and SLOs](../../architecture/12-operations-and-slo.md)). This task does not instrument any real behavior yet — there isn't any — it puts the facade and conventions in place so T0001-02 onward use them from the start instead of retrofitting logging later.

## Implementation notes

New `observability` Gradle subproject, depended on by all seven ADR-0001 modules:

- **Facade only, no bound backend.** `observability` exposes `org.slf4j:slf4j-api:2.0.17` as an `api` dependency, so every module gets the SLF4J facade transitively without picking its own. The concrete backend (`ch.qos.logback:logback-classic:1.5.18` + `net.logstash.logback:logstash-logback-encoder:8.1` for JSON output) is deliberately scoped to `observability`'s own `testImplementation` only — no production module is forced onto a specific backend before a real running process (T0001-02) exists to configure one. All three dependency versions were checked against Maven Central before pinning, not guessed.
- **`LogContext`** (`observability/.../LogContext.kt`): named constants for the correlation fields every log line should carry when applicable (`requestId`, `operationId`, `clusterId`, `restoreEpoch`, `rangeId`, `descriptorGeneration`, `routingEpoch`, `replicaId`, `raftTerm`, `appliedIndex`) — matching the identifiers already used throughout the architecture/API documents — plus a `withContext` scoped-MDC helper that restores prior state (including on exception).
- **`Redacted<T>`**: a value class whose `toString()` always returns `"[redacted]"` regardless of its wrapped value, giving the redaction rule (values/keys/credentials/tokens/certificates never in a log line) a concrete, structural mechanism rather than only a documented convention.
- **Smoke test** (`StructuredLoggingSmokeTest`): drives a real SLF4J logger through Logback into a `LogstashEncoder`, captures the encoded output, and asserts it's genuine structured JSON carrying the `withContext` fields, and that MDC is clear again afterward. A second test proves `Redacted` never leaks its value. Both run under `:observability:test`; verified passing via the JUnit XML report, not just a "BUILD SUCCESSFUL" summary.

## Acceptance criteria

- [x] A logging facade (SLF4J) is a shared dependency available to every module without each module picking its own.
- [x] A documented convention exists for correlation/context fields every future log line should carry when applicable — `LogContext`'s named constants, matching the architecture docs' observability sections.
- [x] A documented redaction rule, backed by a concrete mechanism (`Redacted<T>`), not only a comment.
- [x] A smoke test proves the logging setup actually emits structured output — verified via the JUnit XML report (2/2 tests passed, including the real JSON-encoding assertion).
- [x] Covered by T0001-05's CI (runs as part of `./gradlew build`).

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from the owner's standing logging/tracing requirement. |
| 2026-09-01 | implementer | Implemented | `observability` module added and wired into all seven modules; full `./gradlew build` passes; `observability`'s test XML report confirms 2/2 tests passing. Not yet independently audited. |
