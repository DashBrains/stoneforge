# T0015-07 — Metadata-quorum recovery CA/token re-issuance

| Field | Value |
| --- | --- |
| ADR | [0015 — Bootstrap discovery and authentication](../../adr/0015-bootstrap-discovery-and-authentication.md) |
| Decision package | [Bootstrap authority](../../decisions/0015-bootstrap-authority-decision-package.md) §8 "Metadata-quorum disaster recovery" |
| Bundle | A1 |
| Type | Build |
| Status | Not Started |
| Depends on | T0015-06 |

## Scope

Implement the disaster-recovery path for when trust material itself is suspect: preserve evidence, generate a new restore epoch, rebuild the quorum from a verified backup, and re-issue a new cluster CA and genesis-equivalent token for the recovery set, per [recover metadata quorum](../../operations/recover-metadata-quorum.md).

## Acceptance criteria

- [ ] Recovery requires explicit operator authorization; it never silently invents a new authority.
- [ ] Recovered cluster uses a new restore epoch; pre-restore processes/artifacts fail closed.
- [ ] Old node identities are fenced before the recovered quorum admits traffic.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Bootstrap authority §8](../../decisions/0015-bootstrap-authority-decision-package.md) and [recover metadata quorum](../../operations/recover-metadata-quorum.md). |
