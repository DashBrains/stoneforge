# T0001-06 — Logging and tracing foundation

| Field | Value |
| --- | --- |
| ADR | [0001 — Module and deployment boundaries](../../adr/0001-module-and-deployment-boundaries.md) |
| Decision package | — (Accepted ADR, no Gate-A package; added as standing engineering policy 2026-09-01) |
| Bundle | Foundational |
| Type | Build |
| Status | Done |
| Depends on | T0001-01 |

## Scope

Establish the shared structured-logging and tracing convention every later task builds on: a common logging facade dependency available to every module, a baseline structured (not plain-text-only) log format, and the cardinality/redaction rules already required by the architecture (no secrets, credentials, or unbounded-cardinality labels — range IDs, keys, principals, and certificate subjects need explicit, deliberate handling, per [security and transport](../../architecture/09-security-and-transport.md) and [operations and SLOs](../../architecture/12-operations-and-slo.md)). This task does not instrument any real behavior yet — there isn't any — it puts the facade and conventions in place so T0001-02 onward use them from the start instead of retrofitting logging later.

## Implementation notes

New `observability` Gradle subproject, depended on by all seven ADR-0001 modules:

- **Facade only, no bound backend.** `observability` exposes `org.slf4j:slf4j-api:2.0.17` as an `api` dependency, so every module gets the SLF4J facade transitively without picking its own. The concrete backend (`ch.qos.logback:logback-classic:1.5.18` + `net.logstash.logback:logstash-logback-encoder:8.1` for JSON output) is deliberately scoped to `observability`'s own `testImplementation` only — no production module is forced onto a specific backend before a real running process (T0001-02) exists to configure one. All three dependency versions were checked against Maven Central before pinning, not guessed.
- **`LogContext`** (`observability/.../LogContext.kt`): named constants for the correlation fields every log line should carry when applicable (`requestId`, `operationId`, `clusterId`, `restoreEpoch`, `rangeId`, `descriptorGeneration`, `routingEpoch`, `replicaId`, `raftTerm`, `appliedIndex`) — matching the identifiers already used throughout the architecture/API documents — plus a `withContext` scoped-MDC helper that restores prior state (including on exception).
- **`Redacted<T>`**: a value class whose `toString()` always returns `"[redacted]"` regardless of its wrapped value, giving the redaction rule (values/keys/credentials/tokens/certificates never in a log line) a concrete, structural mechanism rather than only a documented convention.
- **Smoke test** (`StructuredLoggingSmokeTest`): drives a real SLF4J logger through Logback into a `LogstashEncoder`, captures the encoded output, and asserts it's genuine structured JSON carrying the `withContext` fields, and that MDC is clear again afterward. A second test proves `Redacted` never leaks its value. Both run under `:observability:test`; verified passing via the JUnit XML report, not just a "BUILD SUCCESSFUL" summary.

### Remediation (post-audit)

The independent audit found two real gaps:

1. **No tracing at all**, despite the task's own title. Added a `Tracing` facade (`observability/.../Tracing.kt`): `io.opentelemetry:opentelemetry-api:1.51.0` as an `api` dependency (same facade-only pattern as SLF4J — every module gets `Tracer`/`Span` types, but `Tracing.openTelemetry` defaults to `OpenTelemetry.noop()` until an application edge installs a real SDK). `Tracing.withSpan(name) { span -> ... }` starts a span, makes it current, records any exception on it (marking the span an error) before rethrowing, and always ends it. `LogContext` gained `TRACE_ID`/`SPAN_ID` constants and `currentTraceFields()`, which reads `Span.current()` and returns its trace/span IDs (or empty, outside any span) — the log/trace correlation convention the audit also found missing. `TracingSmokeTest` proves all of this against a real `OpenTelemetrySdk` with an in-memory exporter (`opentelemetry-sdk-testing`), not a mock: a real span is produced and captured, an exception inside `withSpan` is recorded as a span event and marks the span an error while still ending it and rethrowing, and a log line taken inside `withSpan` correlates to the exporter-observed span's actual trace/span IDs while a log line taken outside any span correlates to nothing.
2. **`Redacted.value` was a public property**, so a caller could bypass the `toString()` guard entirely via direct field access (e.g. `logger.info("token=" + redacted.value)`). Fixed: `value` is now `private`; the sole access path is a new, deliberately-named `reveal()` method — a grep-able, intentional call site for legitimate use (e.g. handing a credential to an actual auth call), never for logging/formatting. Covered by an extended `StructuredLoggingSmokeTest` case.

Re-verified via `./gradlew :observability:test` (5/5 passing — 2 structured-logging/redaction, 3 tracing — confirmed in the JUnit XML report) and `./gradlew build` after both fixes.

## Acceptance criteria

- [x] A logging facade (SLF4J) is a shared dependency available to every module without each module picking its own.
- [x] A documented convention exists for correlation/context fields every future log line should carry when applicable — `LogContext`'s named constants, matching the architecture docs' observability sections.
- [x] A documented redaction rule, backed by a concrete mechanism (`Redacted<T>`), not only a comment.
- [x] A smoke test proves the logging setup actually emits structured output — verified via the JUnit XML report (2/2 tests passed, including the real JSON-encoding assertion).
- [x] Covered by T0001-05's CI (runs as part of `./gradlew build`).
- [x] (Post-audit) A tracing facade exists (OpenTelemetry API, no-op by default), with a documented log/trace correlation mechanism (`LogContext.currentTraceFields()`) and a test proving real spans through a real SDK.
- [x] (Post-audit) `Redacted`'s wrapped value is not accessible except through a deliberate, named `reveal()` call.

## Independent audit verdict

**Verdict: issues found — remain `Audited`.** Commit `a7d821c` is on `main`; SLF4J is shared through the `observability` module, the application edge binds JSON Logback output, scoped MDC restoration is implemented, and the structured-logging/redaction smoke tests pass. The focused/full Gradle verification passed on 2026-09-02. The task is explicitly a logging **and tracing** foundation, but the repository contains no tracer dependency, tracer/span abstraction, trace-context propagation, log/trace correlation convention, or tracing test. `LogContext` supplies logging MDC only. The claimed redaction mechanism is also an ergonomic display guard rather than structural prevention because `Redacted.value` publicly exposes the original secret; callers can unwrap or interpolate that value directly. The logging half is a useful foundation, but tracing and stronger safe-handling semantics must be implemented and tested before this task can be `Done`.

## Future-task overlap reassessment

Later security/bootstrap tasks prohibit secrets in their own outputs, and later behavior tasks are expected to consume logging/tracing, but none owns the missing common tracing API, propagation/correlation convention, tracing test, or shared redaction abstraction. Those domain-specific requirements do not replace this foundation task, so its blocking tracing finding remains intrinsic. Public access to `Redacted.value` is a hardening concern, not the sole reason this task remains open.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from the owner's standing logging/tracing requirement. |
| 2026-09-01 | implementer | Implemented | `observability` module added and wired into all seven modules; full `./gradlew build` passes; `observability`'s test XML report confirms 2/2 tests passing. Not yet independently audited. |
| 2026-09-02 | independent auditor | Audited | **Issues found.** Reviewed `a7d821c`, observability dependencies/source/tests, application logging configuration, and the standing logging/tracing policy; the focused/full Gradle command passed. Structured logging is present, but no tracing API, context propagation, correlation contract, or tracing test exists, and `Redacted.value` remains publicly unwrap-able, so the task is not `Done`. |
| 2026-09-02 | independent auditor | Audited | **Future-task overlap checked.** Later domain-specific no-secret requirements and tracing consumers do not implement the common tracing/redaction foundation. The missing tracing substrate remains assigned to T0001-06; public wrapper access is recorded as hardening, not the sole blocker. |
| 2026-09-03 | implementer (responding to audit) | Done | Added `Tracing` facade (OpenTelemetry API, no-op default) and `LogContext.currentTraceFields()` for log/trace correlation, both proven by `TracingSmokeTest` against a real SDK with an in-memory exporter. Made `Redacted.value` private with a deliberate `reveal()` accessor as the sole escape hatch. `./gradlew :observability:test` (5/5) and `./gradlew build` both pass. |
