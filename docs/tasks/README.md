# Implementation tasks

> **Status: live execution tracker.** This directory breaks every ADR's remaining work into modular, single-purpose, independently committable, independently auditable tasks. It does not itself change any ADR status, select an unselected mechanism, or claim implementation exists — a task file only reflects what its own audit log records.

- **Date:** 2026-09-01
- **Authority:** task scope and acceptance criteria are derived from the owning ADR, its [decision package](../decisions/README.md) where one exists, and the architecture/API/test documents each decision package's "Contract effects" section names. A task must not contradict any of those; if implementation reveals that it must, the task is blocked and the conflict is resolved back through a decision-package amendment or a new ADR, never by quietly changing scope inside the task.
- **Relationship to the acceptance program:** this tracker is the execution layer beneath [review 015's two-gate model](../reviews/015-proposed-adr-acceptance-program.md). Gate A (design selection) is already complete for every ADR — see the [decision-package portfolio](../decisions/README.md). Tasks are how Gate A's selected design becomes Gate B's implementation and passing evidence. Completing every task linked to an ADR is the **precondition** for requesting that ADR's independent Gate-B evidence assessment; it is not itself a Gate-B pass and does not change any ADR status by itself.

## Task status vocabulary

| Status | Meaning | Who moves it there |
| --- | --- | --- |
| `Not Started` | Scoped and linked to its ADR; no work has begun. | Default at creation. |
| `In Progress` | Actively being implemented on a branch/local change; not yet ready for review. | The implementer. |
| `Blocked` | Cannot proceed — record the blocking task, decision, or open question in the audit log. | Whoever hits the blocker. |
| `Implemented` | Code complete and committable (or committed to a branch); acceptance criteria believed satisfied; not yet independently checked. | The implementer. |
| `Audited` | An independent reviewer (not the implementer) checked the diff against this task's acceptance criteria and recorded a verdict in the audit log. | The independent auditor. |
| `Done` | Audited **and** merged/committed to the integration branch. Closed. | Whoever merges it. |

A task cannot skip `Audited` on the way to `Done` — that is the one rule this tracker exists to enforce. This mirrors the "independent Gate-A reviewer" discipline review 015 already requires at the design level; here it applies at the commit level.

## Task type

- **Build** — produces code, schema, or configuration.
- **Verification** — produces a test harness, fault campaign, or benchmark and its retained evidence artifacts. A verification task's acceptance criteria reference specific planned-evidence IDs from its decision package (e.g. `BA-P0-03`, `RLP-P0-09`); completing it moves those evidence rows from `planned` toward `passing` in the sense review 015 defines, but recording that transition in the ADR's own evidence ledger is a separate, explicit step — a task's own `Done` status is not itself an evidence-ledger update.

## Standing engineering policy

Set 2026-09-01 and applying to every task from that date forward, not only the task in progress when it was set:

1. **Tests where applicable.** Any task that produces behavior (not a pure empty-marker skeleton step) includes its own tests as part of the same commit — never deferred to a separate later "testing" pass. A task's own acceptance criteria may not spell this out line by line, but it is required regardless.
2. **Logging and tracing are wired in as code is built, not bolted on afterward.** Structured logging/tracing is part of implementing behavior, at the same priority as correctness — see [T0001-06](adr-0001/T0001-06-logging-and-tracing-foundation.md) for the shared foundation every later task builds on.
3. **CI verifies every commit.** The project is hosted on GitHub; [T0001-05](adr-0001/T0001-05-continuous-integration.md) wires GitHub Actions to build and test on every push/PR. A task is not genuinely `Implemented` if it only passed on one local machine.

## Task file template

Every task lives at `docs/tasks/adr-<NNNN>/T<NNNN>-<NN>-<slug>.md` and contains:

```markdown
# T<NNNN>-<NN> — <Title>

| Field | Value |
| --- | --- |
| ADR | link |
| Decision package | link, or "— (Accepted ADR, no Gate-A package)" |
| Bundle | Foundational / A1 / A2 / A3 / A4 / B1 / B2 / C1 / C2 |
| Type | Build / Verification |
| Status | current status |
| Depends on | other task IDs, or — |

## Scope
1-3 sentences: exactly what this task builds or verifies, scoped small enough to be one commit or one small PR.

## Acceptance criteria
- [ ] Checklist tied to the owning ADR's invariants and, for Verification tasks, specific planned-evidence IDs.

## Audit log
| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| ... | ... | ... | ... |
```

The audit log is append-only. Never edit a prior row; add a new one for every status change, including a re-open after a failed audit.

## ADR closure rule

A task's `Done` state closes that task, not its ADR. An ADR's task list is **complete** when every task linked to it is `Done`. For the ten ADRs still Proposed (0007–0016), task-list completion is what makes it meaningful to request the independent Gate-B evidence assessment and acceptance review review 015 already defines — that separate, explicit application is still the only thing that may change the ADR header and its `docs/adr/README.md` row to Accepted. For the six already-Accepted ADRs (0001–0006), task-list completion means the accepted direction is now actually implemented and verified; it does not reopen or re-decide their status.

Do not infer acceptance, implementation, or release readiness from task-list completion alone, and do not treat a task's own `Done` status as evidence-ledger evidence — that transition still has to be recorded explicitly in the owning ADR/decision package's evidence ledger per review 015.

## Build order

Foundational tasks (ADRs 0001–0006) come first — everything else depends on the module boundary, range/descriptor model, consensus adapter, storage layout, read-consistency contract, and transaction scope existing before any Proposed-ADR work can be built against them. After that, follow the dependency-ordered bundles already established in the [decision-package portfolio](../decisions/README.md): A1 (0015) → A2 (0008/0007) → A3 (0007/0016) → A4 (0014) → B1 (0012/0009) → B2 (0010) → C1 (0011) → C2 (0013). A task inside a later bundle that depends on an earlier bundle's task is marked in its own `Depends on` field; do not start it before that dependency reaches at least `Implemented`.

## Full task index

### Foundational — ADRs 0001–0006 (Accepted)

| Task | Title | ADR | Type | Status | Depends on |
| --- | --- | --- | --- | --- | --- |
| [T0001-01](adr-0001/T0001-01-module-skeleton.md) | Module skeleton | 0001 | Build | Done | — |
| [T0001-02](adr-0001/T0001-02-standalone-entrypoint.md) | Standalone node entrypoint | 0001 | Build | Done | T0001-01 |
| [T0001-03](adr-0001/T0001-03-embedded-local-api.md) | Embedded local-mode API | 0001 | Build | Done | T0001-01 |
| [T0001-04](adr-0001/T0001-04-embedded-distributed-hosting.md) | Embedded distributed-node hosting contract | 0001 | Build | Done | T0001-01 |
| [T0001-05](adr-0001/T0001-05-continuous-integration.md) | Continuous integration (GitHub Actions) | 0001 | Build | Done | T0001-01 |
| [T0001-06](adr-0001/T0001-06-logging-and-tracing-foundation.md) | Logging and tracing foundation | 0001 | Build | Done | T0001-01 |
| [T0002-01](adr-0002/T0002-01-byte-key-ordering.md) | Byte-key ordering and comparator | 0002 | Build | Implemented | T0001-01 |
| [T0002-02](adr-0002/T0002-02-range-descriptor-model.md) | Range descriptor model | 0002 | Build | Implemented | T0002-01 |
| [T0002-03](adr-0002/T0002-03-generation-epoch-fencing.md) | Generation/epoch fencing logic | 0002 | Build | Implemented | T0002-02 |
| [T0002-04](adr-0002/T0002-04-system-range-bootstrap.md) | System-range bootstrap descriptor | 0002 | Build | Implemented | T0002-02 |
| [T0002-05](adr-0002/T0002-05-split-protocol.md) | Split protocol | 0002 | Build | Blocked | T0002-03, T0004-04, T0003-02 |
| [T0003-01](adr-0003/T0003-01-consensus-adapter-interface.md) | `ConsensusAdapter` interface | 0003 | Build | Not Started | T0002-02 |
| [T0003-02](adr-0003/T0003-02-pin-ratis-3-node-spike.md) | Pin Apache Ratis + 3-node spike | 0003 | Build | Not Started | T0003-01 |
| [T0003-03](adr-0003/T0003-03-crash-ordering-harness.md) | Crash-ordering harness | 0003 | Verification | Not Started | T0003-02, T0004-02 |
| [T0003-04](adr-0003/T0003-04-multi-group-scheduling.md) | Multi-group bounded scheduling | 0003 | Build | Not Started | T0003-02 |
| [T0003-05](adr-0003/T0003-05-prevote-checkquorum-verification.md) | PreVote/CheckQuorum verification | 0003 | Verification | Not Started | T0003-02 |
| [T0003-06](adr-0003/T0003-06-current-term-read-readiness.md) | Current-term read-readiness gate | 0003 | Build | Not Started | T0003-02 |
| [T0004-01](adr-0004/T0004-01-rocksdb-namespace-layout.md) | RocksDB namespace layout | 0004 | Build | Not Started | T0001-01 |
| [T0004-02](adr-0004/T0004-02-atomic-apply-boundary.md) | Atomic apply boundary | 0004 | Build | Not Started | T0004-01, T0003-01 |
| [T0004-03](adr-0004/T0004-03-startup-recovery-procedure.md) | Startup/recovery procedure | 0004 | Build | Not Started | T0004-02 |
| [T0004-04](adr-0004/T0004-04-snapshot-manifest-install.md) | Snapshot manifest and staged install | 0004 | Build | Not Started | T0004-02 |
| [T0005-01](adr-0005/T0005-01-read-consistency-wire-contract.md) | `ReadConsistency` wire contract | 0005 | Build | Not Started | T0002-02 |
| [T0005-02](adr-0005/T0005-02-linearizable-reads.md) | `LINEARIZABLE` reads | 0005 | Build | Not Started | T0005-01, T0003-06 |
| [T0005-03](adr-0005/T0005-03-serializable-reads.md) | `SERIALIZABLE` reads | 0005 | Build | Not Started | T0005-01 |
| [T0006-01](adr-0006/T0006-01-single-range-atomic-batch.md) | Single-range atomic batch | 0006 | Build | Not Started | T0002-02, T0004-02 |
| [T0006-02](adr-0006/T0006-02-cross-range-detection.md) | Cross-range detection | 0006 | Build | Not Started | T0006-01 |

### Bundle A1 — ADR 0015 (bootstrap authority)

| Task | Title | ADR | Type | Status | Depends on |
| --- | --- | --- | --- | --- | --- |
| [T0015-01](adr-0015/T0015-01-cluster-init-join-token-cli.md) | Cluster init / join-token CLI | 0015 | Build | Not Started | T0001-02 |
| [T0015-02](adr-0015/T0015-02-genesis-formation.md) | Genesis formation | 0015 | Build | Not Started | T0015-01, T0002-04 |
| [T0015-03](adr-0015/T0015-03-ongoing-enrollment.md) | Ongoing enrollment | 0015 | Build | Not Started | T0015-02 |
| [T0015-04](adr-0015/T0015-04-client-bootstrap-validation.md) | Client bootstrap validation | 0015 | Build | Not Started | T0015-01 |
| [T0015-05](adr-0015/T0015-05-directory-instance-defense.md) | Directory-instance / copied-identity defense | 0015 | Build | Not Started | T0015-02 |
| [T0015-06](adr-0015/T0015-06-ca-rotation-revocation.md) | CA rotation and revocation | 0015 | Build | Not Started | T0015-03 |
| [T0015-07](adr-0015/T0015-07-metadata-quorum-recovery-reissuance.md) | Metadata-quorum recovery CA/token re-issuance | 0015 | Build | Not Started | T0015-06 |
| [T0015-08](adr-0015/T0015-08-verification.md) | Verification (BA-P0-01…12) | 0015 | Verification | Not Started | T0015-01…07 |

### Bundle A2 — ADR 0008 with ADR 0007 (authorization and replay)

| Task | Title | ADR | Type | Status | Depends on |
| --- | --- | --- | --- | --- | --- |
| [T0008-01](adr-0008/T0008-01-policy-credential-schema.md) | Policy/credential schema | 0008 | Build | Not Started | T0015-04 |
| [T0008-02](adr-0008/T0008-02-policy-enforcement-point.md) | Policy-enforcement point (PEP) | 0008 | Build | Not Started | T0008-01 |
| [T0008-03](adr-0008/T0008-03-policy-propagation-current-revision.md) | Policy propagation + current-revision evidence | 0008 | Build | Not Started | T0008-01 |
| [T0008-04](adr-0008/T0008-04-revocation-audit-sink.md) | Revocation flow + audit sink | 0008 | Build | Not Started | T0008-03 |
| [T0008-05](adr-0008/T0008-05-admin-policy-scopes.md) | Admin policy/issuer/audit scopes | 0008 | Build | Not Started | T0008-01 |
| [T0008-06](adr-0008/T0008-06-joint-replay-after-revocation.md) | Joint replay-after-revocation rule | 0008 | Build | Not Started | T0008-02, T0007-01 |
| [T0008-07](adr-0008/T0008-07-verification.md) | Verification (AR-P0-01…12) | 0008 | Verification | Not Started | T0008-01…06 |

### Bundle A3 — ADR 0007 with ADR 0016 (retention, limits, admission)

| Task | Title | ADR | Type | Status | Depends on |
| --- | --- | --- | --- | --- | --- |
| [T0007-01](adr-0007/T0007-01-session-sequence-ledger.md) | Session/sequence ledger | 0007 | Build | Not Started | T0004-02 |
| [T0007-02](adr-0007/T0007-02-client-session-durability-requirement.md) | Client session-identity durability requirement | 0007 | Build | Not Started | T0007-01 |
| [T0007-03](adr-0007/T0007-03-replicated-gc.md) | Replicated GC | 0007 | Build | Not Started | T0007-01 |
| [T0007-04](adr-0007/T0007-04-snapshot-recovery-integration.md) | Snapshot/recovery integration | 0007 | Build | Not Started | T0007-03, T0004-04 |
| [T0007-05](adr-0007/T0007-05-split-handoff.md) | Split handoff | 0007 | Build | Not Started | T0007-01, T0002-05 |
| [T0007-06](adr-0007/T0007-06-retained-proof-pressure.md) | Retained-proof pressure handling | 0007 | Build | Not Started | T0007-03, T0016-05 |
| [T0007-07](adr-0007/T0007-07-verification.md) | Verification (RLP idempotency rows) | 0007 | Verification | Not Started | T0007-01…06 |
| [T0016-01](adr-0016/T0016-01-resource-limit-profile-schema.md) | `ResourceLimitProfile` schema | 0016 | Build | Not Started | T0002-04 |
| [T0016-02](adr-0016/T0016-02-ingress-admission-enforcement.md) | Ingress admission enforcement | 0016 | Build | Not Started | T0016-01 |
| [T0016-03](adr-0016/T0016-03-amplification-accounting.md) | Amplification accounting | 0016 | Build | Not Started | T0016-02 |
| [T0016-04](adr-0016/T0016-04-permanent-limit-error-contract.md) | Permanent-limit error contract | 0016 | Build | Not Started | T0016-02 |
| [T0016-05](adr-0016/T0016-05-pressure-classification.md) | Pressure classification | 0016 | Build | Not Started | T0016-02, T0007-03 |
| [T0016-06](adr-0016/T0016-06-mixed-version-effective-limit.md) | Mixed-version compatible effective limit | 0016 | Build | Not Started | T0016-01 |
| [T0016-07](adr-0016/T0016-07-verification.md) | Verification (RLP limits rows) | 0016 | Verification | Not Started | T0016-01…06 |

### Bundle A4 — ADR 0014 (bounded-staleness time model)

| Task | Title | ADR | Type | Status | Depends on |
| --- | --- | --- | --- | --- | --- |
| [T0014-01](adr-0014/T0014-01-evidence-record.md) | Evidence record | 0014 | Build | Not Started | T0003-01, T0005-02 |
| [T0014-02](adr-0014/T0014-02-bounded-staleness-admission-formula.md) | `BOUNDED_STALENESS` admission formula | 0014 | Build | Not Started | T0014-01 |
| [T0014-03](adr-0014/T0014-03-stale-serving-path.md) | `STALE` serving path | 0014 | Build | Not Started | T0014-01 |
| [T0014-04](adr-0014/T0014-04-wire-api-shape-update.md) | Wire/API shape update | 0014 | Build | Not Started | T0014-02, T0014-03 |
| [T0014-05](adr-0014/T0014-05-verification.md) | Verification (STM-P0-01…08) | 0014 | Verification | Not Started | T0014-01…04 |

### Bundle B1 — ADR 0012 with ADR 0009 (transition publication and routing epochs)

| Task | Title | ADR | Type | Status | Depends on |
| --- | --- | --- | --- | --- | --- |
| [T0012-01](adr-0012/T0012-01-reconfiguration-intent-record.md) | `ReconfigurationIntent` record | 0012 | Build | Not Started | T0002-03, T0015-03 |
| [T0012-02](adr-0012/T0012-02-descriptor-phase-mapping.md) | Descriptor phase mapping | 0012 | Build | Not Started | T0012-01, T0003-04 |
| [T0009-01](adr-0009/T0009-01-transaction-local-epoch-allocator.md) | Transaction-local epoch allocator | 0009 | Build | Not Started | T0012-02 |
| [T0009-02](adr-0009/T0009-02-multi-descriptor-atomic-publication.md) | Multi-descriptor atomic publication | 0009 | Build | Not Started | T0009-01 |
| [T0012-03](adr-0012/T0012-03-removed-replica-fencing.md) | Removed-replica fencing | 0012 | Build | Not Started | T0012-02 |
| [T0012-04](adr-0012/T0012-04-reconciliation-on-change.md) | Reconciliation on crash/leader-change | 0012 | Build | Not Started | T0012-02 |
| [T0009-03](adr-0009/T0009-03-overflow-restore-handling.md) | Overflow/restore handling | 0009 | Build | Not Started | T0009-01 |
| [T0012-05](adr-0012/T0012-05-verification.md) | Verification (P0-TR-01,02,04,05,06) | 0012 | Verification | Not Started | T0012-01…04 |
| [T0009-04](adr-0009/T0009-04-verification.md) | Verification (P0-TR-03,07,08) | 0009 | Verification | Not Started | T0009-01…03 |

### Bundle B2 — ADR 0010 (sealed backup)

| Task | Title | ADR | Type | Status | Depends on |
| --- | --- | --- | --- | --- | --- |
| [T0010-01](adr-0010/T0010-01-backup-records-coordinator-lease.md) | Backup records + coordinator lease | 0010 | Build | Not Started | T0002-04 |
| [T0010-02](adr-0010/T0010-02-cut-and-seal.md) | Cut + seal | 0010 | Build | Not Started | T0010-01, T0004-04 |
| [T0010-03](adr-0010/T0010-03-seal-closure-barrier-release.md) | Seal closure + barrier release | 0010 | Build | Not Started | T0010-02 |
| [T0010-04](adr-0010/T0010-04-post-release-topology-interlocks.md) | Post-release topology interlocks | 0010 | Build | Not Started | T0010-03, T0012-02 |
| [T0010-05](adr-0010/T0010-05-upload-verification-manifest-closure.md) | Upload, verification, manifest closure | 0010 | Build | Not Started | T0010-03 |
| [T0010-06](adr-0010/T0010-06-cancellation-bounded-cleanup.md) | Cancellation/abandonment + bounded cleanup | 0010 | Build | Not Started | T0010-05 |
| [T0010-07](adr-0010/T0010-07-key-credential-rotation.md) | Key/credential rotation during pin lifetime | 0010 | Build | Not Started | T0010-02, T0015-06 |
| [T0010-08](adr-0010/T0010-08-restore-preflight.md) | Restore preflight + closure-proof validation | 0010 | Build | Not Started | T0010-05 |
| [T0010-09](adr-0010/T0010-09-verification.md) | Verification (P0-BK-01…10) | 0010 | Verification | Not Started | T0010-01…08 |

### Bundle C1 — ADR 0011 (production topology profiles)

| Task | Title | ADR | Type | Status | Depends on |
| --- | --- | --- | --- | --- | --- |
| [T0011-01](adr-0011/T0011-01-topology-label-registration.md) | Topology-label registration + validation | 0011 | Build | Not Started | T0015-03 |
| [T0011-02](adr-0011/T0011-02-fail-closed-placement-admission.md) | Fail-closed placement admission | 0011 | Build | Not Started | T0011-01 |
| [T0011-03](adr-0011/T0011-03-unsafe-topology-status.md) | `UnsafeTopology` status surface | 0011 | Build | Not Started | T0011-02 |
| [T0011-04](adr-0011/T0011-04-placement-explanation-observability.md) | Placement explanation + observability | 0011 | Build | Not Started | T0011-02 |
| [T0011-05](adr-0011/T0011-05-verification.md) | Verification (TOP-01…06) | 0011 | Verification | Not Started | T0011-01…04, T0012-02 |

### Bundle C2 — ADR 0013 (Raft log backend and I/O isolation)

| Task | Title | ADR | Type | Status | Depends on |
| --- | --- | --- | --- | --- | --- |
| [T0013-01](adr-0013/T0013-01-candidate-neutral-benchmark-harness.md) | Candidate-neutral benchmark harness | 0013 | Verification | Not Started | T0004-01, T0016-07 |
| [T0013-02](adr-0013/T0013-02-candidate-a-shared-rocksdb.md) | Candidate A adapter — shared RocksDB | 0013 | Build | Not Started | T0013-01 |
| [T0013-03](adr-0013/T0013-03-candidate-b-dedicated-engine.md) | Candidate B adapter — dedicated append-only engine | 0013 | Build | Not Started | T0013-01 |
| [T0013-04](adr-0013/T0013-04-hot-cold-interference-measurement.md) | Hot/cold interference measurement | 0013 | Verification | Not Started | T0013-02, T0013-03 |
| [T0013-05](adr-0013/T0013-05-recovery-migration-rollback-evidence.md) | Recovery/migration/rollback evidence | 0013 | Verification | Not Started | T0013-02, T0013-03 |
| [T0013-06](adr-0013/T0013-06-backend-selection-proposal.md) | Backend-selection proposal | 0013 | Build | Not Started | T0013-04, T0013-05 |

## Per-ADR rollup

| ADR | Bundle | Tasks | Done | Task list complete? |
| --- | --- | --- | --- | --- |
| 0001 | Foundational | 6 | 6 | Yes (all 6 audited and Done as of 2026-09-03) |
| 0002 | Foundational | 5 | 0 | No (4/5 Implemented; T0002-05 Blocked on T0003-02/T0004-04, which don't exist yet) |
| 0003 | Foundational | 6 | 0 | No |
| 0004 | Foundational | 4 | 0 | No |
| 0005 | Foundational | 3 | 0 | No |
| 0006 | Foundational | 2 | 0 | No |
| 0007 | A2 / A3 | 7 (T0008-06 is the joint replay task, tracked under ADR 0008's folder but required by both) | 0 | No |
| 0008 | A2 | 7 | 0 | No |
| 0009 | B1 | 4 | 0 | No |
| 0010 | B2 | 9 | 0 | No |
| 0011 | C1 | 5 | 0 | No |
| 0012 | B1 | 5 | 0 | No |
| 0013 | C2 | 6 | 0 | No |
| 0014 | A4 | 5 | 0 | No |
| 0015 | A1 | 8 | 0 | No |
| 0016 | A3 | 7 | 0 | No |
| **Total** | | **89** | **6** | |

Update this table's `Done` column and each task's row in the full index whenever a task's status changes — this file is the single place to look for current state; do not let it drift from the individual task files.
