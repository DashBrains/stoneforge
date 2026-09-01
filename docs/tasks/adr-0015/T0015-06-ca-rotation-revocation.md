# T0015-06 — CA rotation and revocation

| Field | Value |
| --- | --- |
| ADR | [0015 — Bootstrap discovery and authentication](../../adr/0015-bootstrap-discovery-and-authentication.md) |
| Decision package | [Bootstrap authority](../../decisions/0015-bootstrap-authority-decision-package.md) §8 "Rotation, compromise, and recovery" |
| Bundle | A1 |
| Type | Build |
| Status | Not Started |
| Depends on | T0015-03 |

## Scope

Implement CA rotation using the overlap-then-cutover pattern from [security and transport](../../architecture/09-security-and-transport.md), and revocation via the existing metadata-fencing mechanism (fence affected node identity or unconsumed enrollment token in committed metadata).

## Acceptance criteria

- [ ] Rotation trusts old and new CA material during a bounded overlap window, then removes old trust only after cutover.
- [ ] Post-cutover, material chained only to the retired CA is rejected.
- [ ] A revoked node identity or unconsumed enrollment token is fenced through the same committed-metadata mechanism as ordinary node fencing — no separate revocation authority.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Bootstrap authority §8](../../decisions/0015-bootstrap-authority-decision-package.md) and [security and transport](../../architecture/09-security-and-transport.md). |
