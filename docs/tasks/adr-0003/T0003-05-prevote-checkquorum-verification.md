# T0003-05 — PreVote/CheckQuorum verification

| Field | Value |
| --- | --- |
| ADR | [0003 — Raft library selection](../../adr/0003-raft-library-selection.md) |
| Decision package | — (ADR 0003 evaluation gate 7) |
| Bundle | Foundational |
| Type | Verification |
| Status | Not Started |
| Depends on | T0003-02 |

## Scope

Deterministically verify PreVote (or a documented equivalent) prevents avoidable term inflation and incumbent disruption when an isolated follower rejoins, against the pinned Ratis version. Separately assess CheckQuorum behavior as a complementary leader self-demotion/readiness mechanism, not a PreVote substitute, per ADR 0003 gate 7.

## Acceptance criteria

- [ ] A partition-heal test isolates a follower, lets its term inflate, then reconnects it against an active healthy leader; no avoidable step-down occurs.
- [ ] CheckQuorum's leader-readiness behavior is tested and documented separately from PreVote's result.
- [ ] Findings recorded against ADR 0003's "Open implementation choices" item on CheckQuorum enablement.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0003 gate 7 (added in response to review-chain finding T2). |
