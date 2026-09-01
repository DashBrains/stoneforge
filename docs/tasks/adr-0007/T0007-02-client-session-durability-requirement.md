# T0007-02 — Client session-identity durability requirement

| Field | Value |
| --- | --- |
| ADR | [0007 — Idempotency retention and garbage collection](../../adr/0007-idempotency-retention-and-garbage-collection.md) |
| Decision package | [Retention, limits, and admission](../../decisions/0007-0016-retention-limits-decision-package.md) §5 item 10, §8 |
| Bundle | A3 |
| Type | Build |
| Status | Not Started |
| Depends on | T0007-01 |

## Scope

Write and enforce the client-contract requirement found during Gate-A review: `client_session_id` must be caller-generated and durable across process/connection restarts, not freshly minted per reconnect. Deliver this as SDK guidance/documentation plus a conformance check any client library ships against.

## Acceptance criteria

- [ ] Any client library this project ships generates the session identifier once and persists it locally, reusing it across reconnects.
- [ ] Documentation states plainly that a fresh session ID per reconnect breaks retry-safety guarantees.
- [ ] Covered by `RLP-P0-13`.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from the Gate-A review finding recorded in the decision package. |
