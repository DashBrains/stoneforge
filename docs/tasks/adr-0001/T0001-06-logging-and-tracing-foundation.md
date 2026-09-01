# T0001-06 — Logging and tracing foundation

| Field | Value |
| --- | --- |
| ADR | [0001 — Module and deployment boundaries](../../adr/0001-module-and-deployment-boundaries.md) |
| Decision package | — (Accepted ADR, no Gate-A package; added as standing engineering policy 2026-09-01) |
| Bundle | Foundational |
| Type | Build |
| Status | Not Started |
| Depends on | T0001-01 |

## Scope

Establish the shared structured-logging and tracing convention every later task builds on: a common logging facade dependency available to every module, a baseline structured (not plain-text-only) log format, and the cardinality/redaction rules already required by the architecture (no secrets, credentials, or unbounded-cardinality labels — range IDs, keys, principals, and certificate subjects need explicit, deliberate handling, per [security and transport](../../architecture/09-security-and-transport.md) and [operations and SLOs](../../architecture/12-operations-and-slo.md)). This task does not instrument any real behavior yet — there isn't any — it puts the facade and conventions in place so T0001-02 onward use them from the start instead of retrofitting logging later.

## Acceptance criteria

- [ ] A logging facade (e.g. SLF4J with a structured backend) is a shared dependency available to every module without each module picking its own.
- [ ] A documented convention exists (in this task's implementation notes) for correlation/context fields every future log line should carry when applicable: request ID, range ID, replica ID, term/index, operation ID — matching the fields already named throughout the architecture docs' "Observability" sections.
- [ ] A documented redaction rule: values, keys, credentials, tokens, and full certificates must never appear in a log line — enforced by convention now, revisited with an automated check once there's real data-bearing code to check.
- [ ] At least one smoke test proves the logging setup actually emits structured output (not just that the dependency resolves).
- [ ] Covered by T0001-05's CI once both land.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from the owner's standing logging/tracing requirement. |
