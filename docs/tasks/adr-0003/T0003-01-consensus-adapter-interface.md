# T0003-01 — `ConsensusAdapter` interface

| Field | Value |
| --- | --- |
| ADR | [0003 — Raft library selection](../../adr/0003-raft-library-selection.md) |
| Decision package | — (Accepted ADR; POC evaluation: [0003 Raft-library evaluation](../../evaluations/0003-raft-library-evaluation.md)) |
| Bundle | Foundational |
| Type | Build |
| Status | Not Started |
| Depends on | T0002-02 |

## Scope

Define the Stoneforge-owned `ConsensusAdapter` interface: submit commands/observe committed entries in per-range order, persist hard state/log before reporting durable, save/restore snapshots at an application-defined boundary, send/receive opaque messages keyed by range/group identity, drive deterministic ticks, expose leadership/readiness state, and perform membership changes without bypassing the replicated state machine. No candidate library types in the signature.

## Acceptance criteria

- [ ] Interface covers every capability ADR 0003's "Direction" section lists.
- [ ] No candidate (Ratis/SOFAJRaft) type appears in the interface's public signature.
- [ ] Interface exposes a leadership/current-term-readiness query distinct from "is leader" (needed by T0003-06/T0005-02).
- [ ] Compiles with a no-op/fake implementation used only for interface-shape tests.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0003's `ConsensusAdapter` contract. |
