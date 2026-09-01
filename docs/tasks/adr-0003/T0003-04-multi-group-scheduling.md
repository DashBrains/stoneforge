# T0003-04 — Multi-group bounded scheduling

| Field | Value |
| --- | --- |
| ADR | [0003 — Raft library selection](../../adr/0003-raft-library-selection.md) |
| Decision package | [0003 Raft-library evaluation](../../evaluations/0003-raft-library-evaluation.md) (conformance experiment 6) |
| Bundle | Foundational |
| Type | Build |
| Status | Not Started |
| Depends on | T0003-02 |

## Scope

Implement bounded scheduling for many independent Raft groups sharing one node/process: bounded per-group memory, proposal, append, and outbound queues, with a hot group unable to starve another group's heartbeats/votes/apply progress.

## Acceptance criteria

- [ ] A node can host many groups with bounded worker/queue resources — no one-thread-per-group model.
- [ ] A hot-group smoke test (saturate one group's proposals/appends) shows bounded cold-group heartbeat/vote/apply progress.
- [ ] Queue depth, rejection, and per-group resource metrics are observable.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0003 conformance experiment 6. |
