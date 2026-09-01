# T0010-01 — Backup records + coordinator lease

| Field | Value |
| --- | --- |
| ADR | [0010 — Backup coordination and sealed snapshots](../../adr/0010-backup-coordination-and-sealed-snapshots.md) |
| Decision package | [Sealed backup](../../decisions/0010-sealed-backup-decision-package.md) §8.1 |
| Bundle | B2 |
| Type | Build |
| Status | Not Started |
| Depends on | T0002-04 |

## Scope

Implement one `BackupOperation` record per `backup_id` and a singleton `BackupCoordinatorLease` in the system range. `CreateBackup` conditionally acquires the lease; a second request queues behind it or returns a `BACKUP_IN_PROGRESS` operation reference — at most one active operation per the decision package's serialization rule.

## Acceptance criteria

- [ ] `BackupOperation` carries every field the decision package's §8.1 lists (cluster ID, restore epoch, format version, retention class, barrier ID/index, descriptor-cut digest, per-range seal state, coordinator fencing token, etc.).
- [ ] State transitions are conditional on `(backup_id, state, coordinator_fencing_token)` and append a durable audit event.
- [ ] Concurrent `CreateBackup` requests are provably serialized, not merely rate-limited.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Sealed backup §8.1](../../decisions/0010-sealed-backup-decision-package.md). |
