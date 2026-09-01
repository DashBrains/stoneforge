# T0003-02 — Pin Apache Ratis + 3-node spike

| Field | Value |
| --- | --- |
| ADR | [0003 — Raft library selection](../../adr/0003-raft-library-selection.md) |
| Decision package | [POC stack recommendation](../../evaluations/poc-stack-recommendation.md) |
| Bundle | Foundational |
| Type | Build |
| Status | Not Started |
| Depends on | T0003-01 |

## Scope

Pin exact Apache Ratis coordinates/tag/modules, implement `ConsensusAdapter` against Ratis, and stand up one Raft group across three local JVM processes. Per the POC recommendation, explicitly check adapter isolation (no Ratis types outside the adapter) within the first one to two days of this task, not at the end.

## Acceptance criteria

- [ ] Exact Ratis coordinates, tag/commit, and resolved dependency tree are recorded (per the "required candidate card" in the [Raft-library evaluation](../../evaluations/0003-raft-library-evaluation.md)).
- [ ] Three local processes form one working Raft group (leader election, log replication) using only the `ConsensusAdapter` interface.
- [ ] Adapter-isolation check performed and recorded: no Ratis type appears in public/durable formats.
- [ ] If the isolation check fails, the failure is recorded per this task's audit log and the [POC stop conditions](../../evaluations/poc-stack-recommendation.md#stop-conditions), not silently worked around.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from the POC stack recommendation (Ratis selected as first candidate). |
