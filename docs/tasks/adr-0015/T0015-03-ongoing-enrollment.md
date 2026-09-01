# T0015-03 — Ongoing enrollment

| Field | Value |
| --- | --- |
| ADR | [0015 — Bootstrap discovery and authentication](../../adr/0015-bootstrap-discovery-and-authentication.md) |
| Decision package | [Bootstrap authority](../../decisions/0015-bootstrap-authority-decision-package.md) §8 "Ongoing enrollment" |
| Bundle | A1 |
| Type | Build |
| Status | Not Started |
| Depends on | T0015-02 |

## Scope

Implement post-genesis node enrollment: a joining/replacement node authenticates via mTLS chained to the cluster CA and presents a single-use enrollment token; the metadata leader validates it against **current committed metadata state** (not a re-checked signature) and records consumption before creating a learner assignment.

## Acceptance criteria

- [ ] A consumed, expired, or revoked enrollment token is rejected by committed metadata state, regardless of whether the caller previously succeeded.
- [ ] Enrollment token consumption never itself changes Raft quorum — it only authorizes a learner assignment, per ADR 0012's committed-configuration authority.
- [ ] This is the property T0015-08's `BA-P0-03` replay tests exercise.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Bootstrap authority §8](../../decisions/0015-bootstrap-authority-decision-package.md). |
