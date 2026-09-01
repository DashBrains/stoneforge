# T0007-07 — Verification (RLP idempotency rows)

| Field | Value |
| --- | --- |
| ADR | [0007 — Idempotency retention and garbage collection](../../adr/0007-idempotency-retention-and-garbage-collection.md) |
| Decision package | [Retention, limits, and admission](../../decisions/0007-0016-retention-limits-decision-package.md) §11 |
| Bundle | A3 |
| Type | Verification |
| Status | Not Started |
| Depends on | T0007-01, T0007-02, T0007-03, T0007-04, T0007-05, T0007-06 |

## Scope

Implement and execute the idempotency-specific rows of the P0 verification specification: `RLP-P0-01`, `02`, `03`, `04`, `05`, `06`, `08`, and `13`.

## Acceptance criteria

- [ ] Every listed row executed with retained artifacts (canonical command bytes, ledger/profile snapshots, checksums, logs, traces).
- [ ] `RLP-P0-06` specifically exercises the decisive split-fence/child-bootstrap/parent-retry case.
- [ ] `RLP-P0-13` specifically exercises the session-durability requirement from T0007-02.
- [ ] Results recorded in ADR 0007's evidence ledger.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Retention, limits, and admission §11](../../decisions/0007-0016-retention-limits-decision-package.md). |
