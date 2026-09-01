# Backup and restore

> **Status: runbook design — not yet implemented.** Stoneforge has no implemented backup format, object store integration, or restore command at this time.

Backups are for recovery from correlated loss, logical error, or unrecoverable quorum loss. They are not a substitute for quorum replication, and a copied live storage directory is not a supported backup.

## Backup design

A planned backup is a coordinated manifest cut, not one globally comparable Raft revision. The manifest includes cluster ID, restore epoch, format/protocol versions, a metadata snapshot identity and committed index, and for every included range a tuple of `(range_id, descriptor_generation, applied_index, applied_term, snapshot_id)`. It also records object names, lengths, checksums, encryption metadata reference, and parent/retention metadata. The manifest itself is signed or stored with tamper-evident integrity protection.

The backup coordinator first commits a backup barrier in strongly consistent metadata. The barrier freezes the descriptor set for the backup operation and serializes conflicting split/merge/restore transitions. Each listed range then creates a snapshot at its own committed applied index and reports that index to the operation. Raft indexes are never compared across ranges. A split that committed before the barrier contributes its successor ranges; a split not committed before the barrier waits until the descriptor cut is captured. After every object is uploaded and verified, the coordinator commits the immutable manifest as `Complete` and releases the barrier. A successful backup means the metadata cut and its exact per-range snapshots can be restored together; it does not claim an MVCC wall-clock snapshot across independently changing ranges.

This currently specified barrier is held for the entire snapshot creation, upload, and verification interval. That is an explicit availability cost: conflicting splits, moves, replica reconfiguration or repair, and restore transitions may be delayed for the full backup duration. Operators must monitor barrier age and blocked-operation count. [ADR 0010](../adr/0010-backup-coordination-and-sealed-snapshots.md) has a Gate-A-selected sealed-cut target, but it is not implemented or Gate-B accepted; this runbook's full-duration barrier remains authoritative until immutable-object pinning, cleanup, manifest closure, topology interaction, coordinator recovery, and restore safety have passing evidence.

### Gate-A-selected sealed-cut target

The proposed future workflow is serialized by a singleton `BackupCoordinatorLease` and durable fencing token. Its metadata `BackupOperation` advances through `CUTTING`, `SEALING`, `SEALED`, `UPLOADING`, and `COMPLETING` before terminal completion or bounded abandonment cleanup. `CUTTING` captures the exact descriptor cut. During `SEALING`, every listed range creates an immutable snapshot for that cut and durably records its seal plus `BackupPin`. The barrier may release only after metadata commits the complete exact seal set as `SEALED`; upload progress alone is never sufficient.

After a future safe release, splits, moves, repairs, drains, replica deletion, cancellation, and cleanup must preserve every pinned parent artifact needed to reconstruct the original cut. Upload and independent object verification proceed from those immutable artifacts, and `Complete` is committed only for the verified manifest/object set. Coordinator restart or lease transfer resumes from committed state under a newer fencing token. The decisive planned fault test releases after `SEALED`, splits a captured parent before upload finishes, and proves restore still reconstructs the original pre-split cut. Until Gate B passes that protocol, operators follow the full-duration procedure above.

A backup reported as successful is usable only after the manifest and every referenced object have been independently verified. Incomplete uploads remain uncommitted and are eligible for later garbage collection only after a retention delay.

The target design is encrypted object storage with separate credentials and retention/immutability appropriate to the recovery policy. Encryption keys, object-store credentials, and raw data values never appear in operation logs. Cross-region or cross-account copies should be validated by reading and hashing the copied objects, not by provider replication status alone.

## Backup operating procedure

1. Confirm metadata quorum, no active restore, healthy backup destination, valid credentials, sufficient object-store capacity, and separately authorized backup scope. Backup authority is distinct from general administration, enrollment-token issuance, policy management, and restore authority.
2. Start a named backup operation with a durable backup ID and retention class. Observe operation phase, source restore epoch, metadata barrier index and age, captured descriptor/configuration/epoch cut, blocked topology-operation count, per-range snapshot indexes, upload rates, pin state, and verification status.
3. Require manifest completion and a post-upload read/verification from an independent process or credentials where feasible. Until Gate B, retain the full-duration barrier through upload and verification even though the proposed sealed-cut design records pins and phases.
4. Monitor backup age, completion duration, manifest verification failures, bytes uploaded, object-store errors, and retention deletions. Alert before the RPO is breached, not only when a job fails.
5. Periodically perform a full restore exercise into an isolated environment. A backup that has never been restored is unproven.

## Restore principles

Restore is a controlled disaster-recovery operation, not an in-place overwrite. It must be authorized, audited, and performed in an isolated network until identity and epoch fencing are established. Restoring a prior point accepts a known RPO loss window; communicate it before reopening writes.

### Planned restore sequence

1. Declare the incident, freeze destructive automation, and preserve original disks/logs. Identify the authoritative manifest and verify its signature/digest, referenced objects, cluster ID, metadata barrier, and complete per-range snapshot set.
2. Build clean recovery hosts. Isolate old nodes and credentials so they cannot contact recovery peers or clients.
3. Restore metadata first into a new quorum with a new `restoreEpoch`; restore all range snapshots referenced by that same manifest. Before service, verify that session-ledger/resource-profile, configuration/transition/fence, backup-pin, manifest, and policy/token record formats are compatible with every recovery participant. Do not combine a newer metadata snapshot with older range objects without a tested consistency mechanism.
4. Verify state checksums, range bounds, descriptor generations, configuration identities/phases, replica configuration, pin closure, and access controls. Fence old identities, revoke superseded enrollment material, and rotate credentials; use operator-authorized recovery CA/genesis material when trust itself is suspect.
5. Reconcile any data outside the recovery point according to an explicit, reviewed plan. Keep writes disabled until the recovered cluster has unambiguous ownership, supported-format compatibility, and operational approval.
6. Test linearizable reads/writes, backup creation, monitoring, and alerting. Record the actual recovery point and recovery duration before reopening production traffic.

A future restore API must require separately authorized restore scope, expected cluster ID, source manifest digest, source/target restore-epoch information, an explicit `--acknowledge-data-loss` equivalent, compatibility status, and an operation ID. It is **not yet implemented**.

## Retention

Retention must cover the maximum detection delay for logical corruption plus regulatory obligations; deletion is rate-limited and never removes the last verified backup. Recovery objectives and cadence remain deployment measurements, not numeric product guarantees in this non-final contract.

For loss of metadata quorum, follow [Recover metadata quorum](recover-metadata-quorum.md). Restore testing requirements are in [Correctness matrix](../testing/correctness-matrix.md) and [Performance methodology](../testing/performance-methodology.md).
