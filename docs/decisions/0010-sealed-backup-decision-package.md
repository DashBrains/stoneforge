# Decision package: 0010 sealed backup

> **Disposition:** **Gate-A decision complete.**
>
> This package recommends a candidate sealed-backup design, approved by the project owner and independently reviewed; it does not change ADR 0010. ADR 0010 remains **Proposed**, its release block remains in force, the [backup runbook](../operations/backup-and-restore.md) remains normative, and all evidence below is **planned**.

## 1. Decision identity

- **Owning ADR:** [ADR 0010 — Backup coordination and sealed snapshots](../adr/0010-backup-coordination-and-sealed-snapshots.md)
- **Package:** 0010 sealed backup decision package
- **Date:** 2026-08-31 (revised)
- **Package author:** Documentation working draft
- **Decision owner:** Project owner/maintainer
- **Required domain approvers:** Project owner/maintainer, applying operations/disaster-recovery and storage judgment directly rather than through separate named enterprise roles
- **Independent Gate-A reviewer:** This review chain (see [review 018](../reviews/018-independent-gate-a-review-and-chain-closure.md) and its follow-on) — did not author this package and is not the decision owner
- **Current disposition:** Gate-A decision complete; Gate B (implementation and passing evidence) has not occurred.

## 2. Blocked claim

The blocked claim is: **the topology barrier may be safely released before all backup uploads finish, and concurrent `CreateBackup` behavior is specified.**

That claim is not available today. The full-duration topology barrier remains authoritative through snapshot creation, upload, and verification. No implementation, runbook, or release may claim early barrier release or a sealed-backup protocol until Gate B acceptance.

## 3. Preserved current behavior

The current backup runbook remains the sole normative design until Gate B:

- a strongly consistent metadata barrier freezes the descriptor set and serializes conflicting split/merge/restore transitions;
- the barrier remains held throughout snapshot creation, upload, and verification;
- the `Complete` manifest is committed only after every object is uploaded and independently verified;
- incomplete uploads are uncommitted and are garbage-collected only after a retention delay;
- a successful restore uses one metadata cut and its exact range snapshots, not cross-range Raft-index comparison or a live filesystem copy;
- operators monitor barrier age and blocked-operation count.

## 4. Dependencies

- The candidate consumes the existing range snapshot safety rules in [Storage and recovery](../architecture/05-storage-and-recovery.md): immutable range-scoped manifests, known applied index, checksums, and crash-safe install.
- It consumes descriptor/lifecycle authority in [Routing and control plane](../architecture/02-routing-and-control-plane.md) and [Range lifecycle and splits](../architecture/04-range-lifecycle-and-splits.md). It does not resolve their Proposed reconfiguration or epoch allocations.
- Metadata authentication, object credentials, encryption-key references, manifest integrity, and restore identity fencing remain subject to ADR 0015 and ADR 0008. This package cannot make an unauthenticated manifest trustworthy.
- This package is independent in the acceptance program, but its implementation must respect accepted lifecycle/product assumptions when those later exist.
- The backup format, API, retention rules, and restore workflow require compatibility, correctness, fault-injection, and performance evidence under the existing testing plans.

## 5. Non-negotiable constraints

The selected implementation must satisfy all ADR 0010 requirements and current recovery safety:

1. One durable metadata transaction captures the immutable descriptor cut for a backup.
2. Every included range supplies an immutable, identified, verified snapshot at its own reported applied index; Raft indices are never globally compared.
3. Durable pins have explicit ownership and protect every object and local file necessary to recreate the snapshot after topology changes.
4. The topology barrier may release only after the descriptor cut is closed and every listed range has durably acknowledged a sealed snapshot and pin.
5. After release, split, move, repair, drain, replica deletion, parent retirement, and restore cannot invalidate a restorable original cut.
6. Coordinator crash, lease transfer, cancellation, upload retry, and resume are idempotent and converge without losing a restorable sealed cut.
7. `Complete` is an atomic manifest-closure transition only after every required immutable object is verified.
8. Cleanup is bounded but never deletes the sole data or metadata needed for a restorable sealed/complete cut.
9. Encryption-key and credential rotation preserve read access to pinned objects for the required retention period without placing secrets in operation logs.
10. The design explicitly serializes or otherwise proves safe concurrent `CreateBackup` operations.
11. A split after early barrier release and before upload completion must restore the original pre-split cut.

## 6. Alternatives

| Candidate | Summary | Rejected / retained tradeoff |
| --- | --- | --- |
| A. Retain full-duration barrier | Existing runbook: hold barrier until upload and verification complete. | This remains authoritative before Gate B and is the simplest proven-safe baseline, but has full-backup availability cost and does not unblock ADR 0010. |
| B. **Recommended: serialized sealed-cut protocol** | Hold barrier only through an atomic cut plus all range seals/pins; release after a durable `SEALED` state. Upload and verify immutable pinned objects after release; serialize backup creation. | Requires robust pin/lease/cleanup state and proofs, but minimizes the correctness surface for V1 concurrency and safely permits post-seal topology activity. |
| C. Per-range upload first, no durable seal/pin | Release once each range says it has started a snapshot. | A source replica, parent, or local checkpoint can disappear while upload is incomplete; no restore proof. Rejected. |
| D. Independent concurrent sealed backups | Each backup receives its own cut, pins, coordinator lease, cleanup, and manifest. | May improve throughput but multiplies retention, pin arbitration, and failure combinations. Defer until measured need and separate proof; not selected for V1. |
| E. Object-store copy-on-write/versioning as the only pin | Rely solely on provider versioning/retention for later upload/restore. | Does not protect a local snapshot before upload, makes portability/provider behavior part of correctness, and cannot identify the exact source cut. Rejected. |

## 7. Decision criteria

The comparison prioritizes restore correctness under topology change and crash, precise authority/ownership, no data deletion before safe closure, idempotent operation recovery, safe credential/key rotation, operability and bounded cleanup, compatibility and migration, object-store portability, and measurable reduction in topology-block time. Availability benefit is never allowed to weaken the original-cut restore proof.

## 8. Selected direction

**Gate-A selected direction: candidate B, a serialized, durable sealed-cut protocol.** The following is the proposed future protocol, not current behavior.

### 8.1 Durable records and serialization

The system range stores one `BackupOperation` per `backup_id` and one singleton `BackupCoordinatorLease`. `CreateBackup` conditionally acquires the lease; another request queues behind it or returns a documented `BACKUP_IN_PROGRESS` operation reference. There is at most one active operation in `CUTTING`, `SEALING`, `SEALED`, `UPLOADING`, or `COMPLETING` state.

`BackupOperation` contains: cluster ID; source `restore_epoch`; format/protocol version; retention class and expiry; barrier ID/index; descriptor-cut digest and exact descriptor tuples; per-range seal state; snapshot manifest identity; local and remote object identity/checksums/lengths; pin IDs and expiry; coordinator fencing token; cancellation state; encryption-key reference; credential reference (not credential material); and manifest digest/state. State transitions are conditional on `(backup_id, state, coordinator_fencing_token)` and append a durable audit event.

### 8.2 Cut, seal, and safe barrier release

1. **Cutting:** acquire the coordinator lease and commit a metadata barrier transaction. It captures the complete descriptor set and topology-generation/epoch view for the operation, records `CUTTING`, and blocks conflicting lifecycle changes.
2. **Sealing:** for every descriptor in the captured cut, the coordinator sends `SealBackupRange(backup_id, cut_descriptor_digest, fencing_token)`. The range leader creates an immutable snapshot at a known applied index, fsyncs its snapshot manifest, validates range ID/bounds/configuration/descriptor generation, and durably creates a `BackupPin` over its manifest, checkpoint files, and any required Raft/log prefix until the operation is terminal plus retention policy permits release. It then records/acknowledges `(snapshot_id, applied_index, applied_term, manifest digest, pin_id, object list digest)`.
3. **Seal closure:** the coordinator validates that acknowledgements exactly cover the descriptor cut, then commits `SEALED` in one metadata transaction with the complete immutable seal set and pin identities. Missing, duplicate, mismatched, or stale acknowledgements leave the operation `SEALING` and retain the barrier.
4. **Release:** only after the `SEALED` commit succeeds does the same/next conditional metadata transition remove the topology barrier. The barrier release audit must reference the sealed-cut digest. The coordinator then moves to `UPLOADING`.

No upload progress, range-leader promise, or object-store acknowledgement is a substitute for a locally durable seal and pin. This is the exact early-release condition.

### 8.3 Post-release topology and fencing behavior

A snapshot is an immutable artifact for the captured range identity and descriptor generation; it is not retargeted after a split or membership change. After `SEALED`:

- **Split:** a child/parent lifecycle transition may proceed, but the parent pin and sealed original snapshot remain until complete/abandoned cleanup proves safe. Restore uses the original parent snapshot from the cut, not successor snapshots.
- **Move, repair, drain, or replica deletion:** the workflow checks active `BackupPin`s before deleting local snapshot files or truncating required logs. It may retire a serving replica only after transferring/verifying an equivalent immutable sealed artifact to durable backup staging, or it blocks/defers deletion.
- **Parent retirement:** cannot collect the parent snapshot/manifests or release their pins while a sealed operation references them.
- **Restore:** conflicts with any active backup and is serialized by the same coordinator lease/barrier. It is never applied in-place to invalidate a source cut.

### 8.4 Upload, completion, cancellation, and recovery

Upload workers use idempotent object names derived from `(cluster_id, restore_epoch, backup_id, range_id, snapshot_id, object digest)` and verify returned length/digest by an independent read using separate credentials where feasible. The coordinator can resume an operation only after acquiring a higher fencing token; workers reject older tokens. Range and metadata leader changes re-read the operation and seal records, then resume idempotently rather than resealing a different cut.

Cancellation before `SEALED` abandons the operation only after the barrier is released/rolled back and no seal records are committed; partial local artifacts follow a retention-delayed cleanup path. Cancellation after `SEALED` becomes `ABANDONED`: it retains the sealed cut and pins until cleanup has durably proved either that all objects are deleted under policy or that a complete manifest was finalized. It must never label an incomplete operation `Complete`.

`COMPLETING` verifies every listed remote object, writes the immutable signed/tamper-evident manifest, and atomically commits `Complete` only when the manifest digest closes over the metadata cut and every range seal/object digest. A completed manifest owns remote-object retention; it may then replace local pins according to a tested durability/retention policy. Coordinator crash, lease expiry, and retry preserve the same `backup_id`, cut digest, seal set, and object identities.

### 8.5 Rotation and restore proof

Pinned object metadata references a versioned encryption-key identifier and credential policy, never secrets. Key rotation either retains decrypt capability for every referenced key through backup retention or performs a verified copy/re-encryption and atomically adds its new object/key identity before retiring the old object. Credential rotation grants overlap access sufficient for verify/resume and records only credential reference/version.

The restore proof is: `Complete.manifest_digest` authenticates one `(cluster_id, restore_epoch, descriptor_cut_digest)` and a complete one-to-one set of sealed `(range_id, descriptor_generation, applied_index, applied_term, snapshot_id, manifest_digest, object_digest_set)` records. Later descriptor changes cannot alter these identities; active pins prevent their loss before durable upload/closure. Restore validates this closure, restores metadata from the exact cut, then restores exactly those range snapshots. Thus a split after release cannot substitute children for the original parent cut.

## 9. Contract effects

| Area | Required future source impact |
| --- | --- |
| Architecture | Update architecture 04, 05, 06, 07, and 12 with `BackupOperation`, seal/pin ownership, exact release condition, topology interlocks, object closure, and recovery. Preserve Proposed/open wording until Gate B. |
| API / protobuf | Review `admin-v1.proto` for create/status/cancel/resume backup operations, operation/backup IDs, cancellation semantics, and restore acknowledgement. Define internal range sealing/pin RPCs and fencing-token validation in `internal-raft-v1.proto` if required. |
| Durable format | Version and checksum `BackupOperation`, lease/fencing token, barrier, seal acknowledgement, `BackupPin`, snapshot/object manifest, retention state, and key-reference metadata. Snapshot manifests must retain the existing range identity/bounds/configuration fields. |
| Error model | Add stable reasons for backup in progress, seal mismatch, pin unavailable, barrier conflict, stale coordinator, incomplete manifest, object verification failure, and rotation access failure, with safe operator actions in `error-model.md`. |
| Compatibility / migration | New backup format must be self-describing and restore rejects unsupported versions before mutation. Mixed-version activation is blocked until all potential range sealers understand pins and fencing. Downgrade is blocked after a sealed/complete record the target cannot safely preserve; provide preflight, drain/finish/abandon rules, and documented rollback boundary. |
| Recovery / rollback | A restarted coordinator acquires a new fencing token, reads durable state, and resumes only the exact cut. A partial implementation failure reverts to holding the full-duration barrier, not early release. Restore remains isolated, authorized, and creates a new restore epoch as the runbook requires. |
| Operations / observability | Update backup/restore, metadata-quorum recovery, add/drain, and upgrade/rollback runbooks. Export barrier age, blocked topology count, seal progress/latency, pin count/age/bytes, coordinator lease/fencing changes, upload/retry/verification status, abandoned cleanup age, key-reference age, manifest closure, and restore-drill outcome. |

## 10. Invariant trace

| ADR 0010 requirement | Selected-design location | Affected source documents | P0 evidence |
| --- | --- | --- | --- |
| 1. Metadata transaction captures cut | 8.1–8.2 | operations backup; architecture 06 | P0-BK-01 |
| 2. Per-range seal and identity | 8.2 | architecture 05; internal API | P0-BK-01, P0-BK-02 |
| 3. Durable pin ownership/files | 8.2, 8.3 | architecture 05; add/drain runbook | P0-BK-02, P0-BK-03 |
| 4. Release condition | 8.2 | operations backup; architecture 06 | P0-BK-01 |
| 5. Lifecycle interaction | 8.3 | architecture 04, 07; add/drain | P0-BK-03 |
| 6. Retry/crash/lease/cancel/resume | 8.4 | architecture 06; admin/internal API | P0-BK-04 |
| 7. Manifest closure / Complete | 8.4 | operations backup; storage/recovery | P0-BK-05 |
| 8. Bounded abandoned cleanup | 8.4 | operations backup; architecture 12 | P0-BK-06 |
| 9. Key / credential rotation | 8.5 | architecture 09; backup runbook | P0-BK-07 |
| 10. Restore proof | 8.5 | operations backup; correctness matrix | P0-BK-03, P0-BK-08 |
| 11. Concurrent CreateBackup rule | 8.1 | admin API; operations backup | P0-BK-09 |

## 11. P0 verification specification

All scenarios are **planned**. Every execution retains implementation/schema/object-format versions, reference topology, deterministic seed and fault schedule, operation/lease/audit traces, barrier and descriptor-cut records, seal and pin records, range committed/applied state, object listings/lengths/checksums, independent-read verification logs, restore logs/checksums, metrics, and oracle result. Passing means all documented assertions hold for the configured deterministic repetitions; flaky or waived scenarios become `quarantined` with owner, expiry, and release restriction.

| ID | Scenario, injection boundary, and topology | Oracle / pass threshold |
| --- | --- | --- |
| P0-BK-01 | Multi-range reference topology. Attempt split immediately before cut, during sealing, and after all seals but before release; kill coordinator around `SEALED` and barrier-release commit. | Barrier remains through any incomplete seal; release occurs only after an exact durable seal set; cut contains either committed predecessor/successors as required, never a mixed topology. |
| P0-BK-02 | Kill range leader/process before manifest fsync, after manifest fsync, after pin creation, and before/after seal acknowledgement. | No acknowledged seal lacks a durable immutable snapshot and pin; recovery removes only uncommitted staging and preserves committed pins/artifacts. |
| P0-BK-03 | **Required decisive case:** seal parent, release barrier, split parent before upload completes; also exercise move, repair, drain, replica deletion, and parent retirement. | Original metadata cut restores exact sealed parent snapshot successfully; successor topology cannot delete or substitute required source data. |
| P0-BK-04 | Coordinator crash, metadata leader loss, range leader transfer, stale worker token, unknown create/cancel/resume response. | Exactly one operation/cut per backup ID; newer lease resumes same records; stale workers cannot mutate state; no reseal of a changed cut. |
| P0-BK-05 | Corrupt, truncate, duplicate, or omit uploaded object; fail independent read; interrupt manifest commit. | `Complete` is impossible without every verified object and closed digest set; failed operation remains non-complete and restorable artifacts remain protected. |
| P0-BK-06 | Cancel before and after `SEALED`; exhaust cleanup retries; advance retention timer; simulate partial object deletion. | Cleanup is bounded and observable but never deletes objects/pins required by a sealed or complete restorable cut; terminal state and owner are explicit. |
| P0-BK-07 | Rotate object credentials and encryption key during sealing, upload, and retention; revoke old access before/after verified re-encryption. | Resume/restore retains authorized decrypt/read path for every retained object; no key or credential material appears in logs or records. |
| P0-BK-08 | Restore a complete backup after later topology changes into isolated recovery hosts. | Manifest closure, cluster ID, restore epoch, descriptor set, range bounds/generations/configurations, and all snapshot checksums validate before writes reopen. |
| P0-BK-09 | Submit overlapping `CreateBackup`, cancellation, and restore requests during every operation phase. | Exactly one active backup under the selected serialization rule; other requests are safely queued/referenced/rejected; restore does not invalidate an active source cut. |
| P0-BK-10 | Reference-topology backup workload with controlled topology pressure before/after safe release. | Retained metrics show barrier duration, seal latency, blocked lifecycle operations, pin bytes/age, upload/verify duration, and cleanup; compare using performance methodology without inventing a product SLO. |

## 12. Implementation plan

1. Assign implementation and evidence owners; the Gate-A selection is complete, while ADR status and release language remain unchanged until Gate B.
2. Specify/version operation, lease, cut, seal, pin, manifest, key-reference, and cleanup records plus conditional state-transition rules.
3. Implement serialized lease acquisition, full-duration barrier fallback, exact cut capture, and range-side durable seal/pin creation.
4. Implement `SEALED` closure and only then conditional barrier release; add topology workflows that honor active pins.
5. Implement fenced upload/resume, independent verification, atomic manifest closure, cancellation/abandonment, retention-delayed cleanup, and key/credential rotation handling.
6. Implement restore preflight that validates the closure proof and updates the relevant architecture, APIs, error model, operations, compatibility, and test plans.
7. Run/retain P0 evidence and request an independent Gate-B assessment. Only explicit Gate-B approval may change ADR 0010 and index status to Accepted or clear the early-release release block.

## 13. Evidence ledger

| Evidence ID | State | Artifact location | Environment / execution date | Result | Owner / reviewer |
| --- | --- | --- | --- | --- | --- |
| P0-BK-01 | `planned` | To be assigned in backup cut/seal fault harness | Not executed | No result | Owner pending / reviewer pending |
| P0-BK-02 | `planned` | To be assigned in range seal durability harness | Not executed | No result | Owner pending / reviewer pending |
| P0-BK-03 | `planned` | To be assigned in split-after-release restore harness | Not executed | No result | Owner pending / reviewer pending |
| P0-BK-04 | `planned` | To be assigned in coordinator recovery harness | Not executed | No result | Owner pending / reviewer pending |
| P0-BK-05 | `planned` | To be assigned in object/manifest corruption harness | Not executed | No result | Owner pending / reviewer pending |
| P0-BK-06 | `planned` | To be assigned in cancellation/cleanup harness | Not executed | No result | Owner pending / reviewer pending |
| P0-BK-07 | `planned` | To be assigned in rotation access harness | Not executed | No result | Owner pending / reviewer pending |
| P0-BK-08 | `planned` | To be assigned in isolated restore drill | Not executed | No result | Owner pending / reviewer pending |
| P0-BK-09 | `planned` | To be assigned in operation concurrency harness | Not executed | No result | Owner pending / reviewer pending |
| P0-BK-10 | `planned` | To be assigned under performance methodology | Not executed | No result | Owner pending / reviewer pending |

ADR 0010 is ineligible for Gate B until every required P0 row is `passing`, or an independent review approves a valid `not-applicable` rationale. `planned`, `implemented`, and `quarantined` evidence cannot satisfy Gate B.

## 14. Disposition

**Gate-A decision complete — candidate B approved.** The recommendation does not authorize early barrier release. Keep ADR 0010 **Proposed**, retain its release block, and retain the full-duration topology barrier from the backup runbook until implementation, all P0 passing evidence, independent Gate-B assessment, and explicit approval support `Accept ADR`.
