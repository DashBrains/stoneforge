# T0013-05 — Recovery/migration/rollback evidence

| Field | Value |
| --- | --- |
| ADR | [0013 — Raft log backend and I/O isolation](../../adr/0013-raft-log-backend-and-io-isolation.md) |
| Decision package | [Raft log and I/O isolation](../../decisions/0013-raft-log-io-isolation-decision-package.md) `LOG-01`, `02`, `03`, `06`, `07` |
| Bundle | C2 |
| Type | Verification |
| Status | Not Started |
| Depends on | T0013-02, T0013-03 |

## Scope

Execute crash/power-loss ordering, fsync/truncation/snapshot campaigns, corruption/quarantine handling, mixed-version migration/rollback, and engine-versus-physical-device isolation comparison for both candidates.

## Acceptance criteria

- [ ] Every candidate demonstrates no acknowledged-write loss and safe quarantine-on-corruption, or is disqualified with the failure recorded.
- [ ] Migration/rollback fixtures prove old/new tooling either safely interoperate or reject clearly.
- [ ] Results recorded in ADR 0013's evidence ledger and handed to T0013-06.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from `LOG-01`–`03`,`06`–`07` in [Raft log and I/O isolation](../../decisions/0013-raft-log-io-isolation-decision-package.md). |
