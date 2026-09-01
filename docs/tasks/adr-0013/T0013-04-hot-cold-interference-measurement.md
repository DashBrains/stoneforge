# T0013-04 — Hot/cold interference measurement

| Field | Value |
| --- | --- |
| ADR | [0013 — Raft log backend and I/O isolation](../../adr/0013-raft-log-backend-and-io-isolation.md) |
| Decision package | [Raft log and I/O isolation](../../decisions/0013-raft-log-io-isolation-decision-package.md) `LOG-04`, `LOG-05` |
| Bundle | C2 |
| Type | Verification |
| Status | Not Started |
| Depends on | T0013-02, T0013-03 |

## Scope

Measure hot-range compaction/WAL/fsync/repair pressure against cold-range append-acknowledgement, heartbeat/vote, election, current-term-commit, and linearizable-read-readiness tails for both candidates, using ADR 0016's accepted admission/scheduler assumptions.

## Acceptance criteria

- [ ] Both candidates measured under identical hot/cold pressure scenarios from T0013-01's harness.
- [ ] Read-readiness latency under storage pressure is explicitly measured (the round-8 finding), not inferred from throughput alone.
- [ ] Results recorded per [performance methodology](../../testing/performance-methodology.md).

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from `LOG-04`/`LOG-05` in [Raft log and I/O isolation](../../decisions/0013-raft-log-io-isolation-decision-package.md). |
