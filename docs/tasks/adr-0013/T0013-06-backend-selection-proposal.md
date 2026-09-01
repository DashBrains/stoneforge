# T0013-06 — Backend-selection proposal

| Field | Value |
| --- | --- |
| ADR | [0013 — Raft log backend and I/O isolation](../../adr/0013-raft-log-backend-and-io-isolation.md) |
| Decision package | [Raft log and I/O isolation](../../decisions/0013-raft-log-io-isolation-decision-package.md) §12 step 6 |
| Bundle | C2 |
| Type | Build |
| Status | Not Started |
| Depends on | T0013-04, T0013-05 |

## Scope

After T0013-04/05's evidence exists, amend the decision package with a selected backend/isolation layout and route the amendment through its own independent Gate-A review — this task does not itself select a backend by completing the benchmark work.

## Acceptance criteria

- [ ] The proposal is a reviewed decision-package amendment naming an accountable owner, not an inference from raw benchmark numbers.
- [ ] The selection is backed by the retained evidence from T0013-04/05, matched hardware/workload/repetitions, not best-case throughput.
- [ ] Completing this task's Gate-A amendment is the trigger for ADR 0013's own T0013-01…05 tasks to be considered a complete task list per this tracker's ADR-closure rule.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Raft log and I/O isolation §12](../../decisions/0013-raft-log-io-isolation-decision-package.md). |
