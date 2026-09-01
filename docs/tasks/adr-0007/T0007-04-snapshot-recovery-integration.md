# T0007-04 — Snapshot/recovery integration

| Field | Value |
| --- | --- |
| ADR | [0007 — Idempotency retention and garbage collection](../../adr/0007-idempotency-retention-and-garbage-collection.md) |
| Decision package | [Retention, limits, and admission](../../decisions/0007-0016-retention-limits-decision-package.md) §8 |
| Bundle | A3 |
| Type | Build |
| Status | Not Started |
| Depends on | T0007-03, T0004-04 |

## Scope

Serialize retained ledger records and session tombstones into range snapshots; validate them on installation/recovery so a restored replica gives exactly the same replay/expiry result as before the snapshot.

## Acceptance criteria

- [ ] Snapshot manifest includes the ledger/tombstone state (extends T0004-04).
- [ ] Installed/recovered ledger produces identical replay outcomes to the pre-snapshot state for a fixed test set.
- [ ] Corrupt or incompatible ledger data in a snapshot is rejected, not guessed past.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Retention, limits, and admission §8](../../decisions/0007-0016-retention-limits-decision-package.md). |
