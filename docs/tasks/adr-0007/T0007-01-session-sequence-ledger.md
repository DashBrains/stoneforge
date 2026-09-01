# T0007-01 — Session/sequence ledger

| Field | Value |
| --- | --- |
| ADR | [0007 — Idempotency retention and garbage collection](../../adr/0007-idempotency-retention-and-garbage-collection.md) |
| Decision package | [Retention, limits, and admission](../../decisions/0007-0016-retention-limits-decision-package.md) §8 "Retention and GC protocol" |
| Bundle | A3 |
| Type | Build |
| Status | Not Started |
| Depends on | T0004-02 |

## Scope

Implement the replicated session/sequence idempotency ledger: identity = `(scope, client_session_id, monotonically increasing sequence)`; a canonical semantic fingerprint (excluding routing/transport-only fields); equal-fingerprint retry returns the durable original result; a differing fingerprint returns `IDEMPOTENCY_CONFLICT`.

## Acceptance criteria

- [ ] Ledger entry is part of T0004-02's atomic apply write — never a separate, non-atomic write.
- [ ] A sequence below the scope's high-water mark, or already retired, returns the explicit `IDEMPOTENCY_EXPIRED` outcome rather than being silently proposed as new.
- [ ] Fingerprint includes every semantic field (batch order, predicates, idempotency identity) and excludes routing hints.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Retention, limits, and admission §8](../../decisions/0007-0016-retention-limits-decision-package.md). |
