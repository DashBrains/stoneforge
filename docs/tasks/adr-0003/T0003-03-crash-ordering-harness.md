# T0003-03 — Crash-ordering harness

| Field | Value |
| --- | --- |
| ADR | [0003 — Raft library selection](../../adr/0003-raft-library-selection.md) |
| Decision package | [0003 Raft-library evaluation](../../evaluations/0003-raft-library-evaluation.md) (conformance experiment 2) |
| Bundle | Foundational |
| Type | Verification |
| Status | Not Started |
| Depends on | T0003-02, T0004-02 |

## Scope

Build the persistence-order harness: kill/fail the process or storage at every named boundary (hard state, new entries, outgoing messages, committed entries, state-machine apply, client acknowledgement) and assert recovery preserves every acknowledged effect and never invents an uncommitted one.

## Acceptance criteria

- [ ] Fault injection covers every boundary named in the [Raft-library evaluation](../../evaluations/0003-raft-library-evaluation.md)'s conformance experiment 2.
- [ ] Recovered committed histories are prefix-compatible across repeated runs with retained seeds.
- [ ] Any applied-ahead or acknowledged-lost observation fails the campaign and preserves artifacts (disks, logs, traces) rather than retrying into a pass.
- [ ] Results recorded against the [correctness matrix](../../testing/correctness-matrix.md)'s "Data writes" row.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0003 conformance experiment 2. |
