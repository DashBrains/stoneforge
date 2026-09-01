# T0013-01 — Candidate-neutral benchmark harness

| Field | Value |
| --- | --- |
| ADR | [0013 — Raft log backend and I/O isolation](../../adr/0013-raft-log-backend-and-io-isolation.md) |
| Decision package | [Raft log and I/O isolation](../../decisions/0013-raft-log-io-isolation-decision-package.md) §8, §12 step 3 |
| Bundle | C2 |
| Type | Verification |
| Status | Not Started |
| Depends on | T0004-01, T0016-07 |

## Scope

Build the reproducible comparison harness: matched topology, storage classes, durability configuration, datasets, workloads, and fault hooks so candidate Raft-log placements can be compared without assuming a winner. Consumes ADR 0016's accepted admission/scheduler assumptions as an input.

## Acceptance criteria

- [ ] Harness runs an identical workload/fault schedule against any plugged-in candidate adapter.
- [ ] No candidate is favored by harness configuration (matched hardware, durability settings, measurement window).
- [ ] Explicitly does not select a backend — this task builds the measuring instrument only.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Raft log and I/O isolation §8](../../decisions/0013-raft-log-io-isolation-decision-package.md). |
