# ADR 0013 Raft log I/O isolation decision package

> **Package status:** Gate-A decision complete — the evaluation methodology and dependency on ADR 0016 are approved; no backend, queue policy, or physical-device layout is selected, correctly, since none can be chosen responsibly without benchmark evidence. This package does not change ADR 0013's Proposed status, any release block, or the storage-format freeze condition.

## 1. Decision identity

- **Owning ADR:** [ADR 0013](../adr/0013-raft-log-backend-and-io-isolation.md)
- **Related accepted ADR:** [ADR 0004](../adr/0004-rocksdb-layout-and-durability.md), limited to its accepted state-machine durability and logical separation decisions
- **Package owner:** Project owner/maintainer
- **Required approvers:** Project owner/maintainer, applying storage and distributed-systems judgment directly rather than through separate named roles
- **Independent Gate-A reviewer:** This review chain (see [review 018](../reviews/018-independent-gate-a-review-and-chain-closure.md) and its follow-on) — did not author this package and is not the decision owner
- **Date:** 2026-08-31 (revised)
- **Current disposition:** Gate-A decision complete on methodology; evidence-driven evaluation, no backend winner yet — that's correct, not incomplete

## 2. Blocked claim

Production storage formats cannot be frozen until ADR 0013 selects and evidences the Raft-log backend, durability contract, I/O-isolation requirement, recovery behavior, and migration/rollback contract. Neither a RocksDB-backed log nor a dedicated engine may be represented as the accepted production backend.

## 3. Preserved current behavior

`raft_log` remains a logical storage area. RocksDB remains the accepted local state-machine engine; the accepted atomic apply boundary, durable applied index, snapshot staging, and recovery fencing from ADR 0004 remain authoritative. No physical Raft-log placement, queue policy, or device-isolation configuration is selected by this Gate-A-complete methodology package.

## 4. Dependencies

- **ADR 0016 is a required input:** its selected, compatible resource limits, admission layers, queue accounting, and scheduler/fairness assumptions must inform the I/O-isolation evaluation. No backend winner will be proposed before those inputs and their relevant evidence exist.
- ADR 0004's accepted state-machine durability boundary cannot be weakened.
- Architecture 03 and 05 define Raft persistence, acknowledgement, apply, snapshot, and recovery invariants that every candidate must preserve.
- The performance methodology, fault plan, correctness matrix, and compatibility plan are planned strategies, not current evidence.

## 5. Non-negotiable constraints

- A Raft append acknowledgement cannot claim persistence that a power loss can forget.
- Hard state, log append, truncation, snapshot, restart, and apply ordering must preserve the accepted durable applied-state boundary.
- A hot range's compaction, WAL, fsync, repair, or transport pressure must not create unbounded cold-range interference; bounded queues and fairness must align with ADR 0016's Gate-A-selected Proposed behavior and its eventual Gate-B evidence.
- Corrupt or missing local Raft/storage state is quarantined and recovered through a valid quorum/snapshot path, never guessed into service.
- Migration, rollback, mixed-version, and restore behavior must fail closed and preserve a readable/recoverable format.
- Benchmark throughput alone is insufficient: the decision depends on tails, control-path delay, recovery, fault behavior, operational complexity, and reproducible artifacts.

## 6. Alternatives

| Candidate | Potential benefit | Principal risk / unresolved evidence |
| --- | --- | --- |
| A. RocksDB-backed Raft log in the node database | Fewer storage systems and a simpler operational footprint | Shared WAL, write stalls, compaction, fsync queues, and device contention may couple independent ranges; ordering/recovery and fairness require measured validation. |
| B. Dedicated append-only Raft-log engine | May isolate log append and compaction paths from RocksDB state-machine work | Adds a second durable format, cross-engine recovery/rollback coordination, migration complexity, and possibly shared-device contention. |
| C. Another reviewed backend or layout | May provide a better measured isolation/recovery tradeoff | Must define equivalent durability, operational, migration, and corruption semantics; no such candidate is currently evidenced. |
| D. Physical-device isolation with either eligible engine | May mitigate device queue contention | Adds deployment cost and failure-domain/operational requirements; necessity and sufficiency are unproven. |

No candidate is ranked or accepted before controlled comparative evidence and ADR 0016 inputs.

## 7. Decision criteria

Evaluate each candidate against durable append/hard-state ordering; fsync, truncation, snapshot, and restart semantics; hot-to-cold latency propagation; append acknowledgement, heartbeat/vote, election, current-term-commit, and linearizable-read-readiness tails; bounded queue/fairness compatibility with ADR 0016; corruption isolation; migration/rollback; observability; operator burden; and the incremental value of engine or physical-device isolation on the three-zone reference topology.

A candidate must meet explicit P0 safety oracles first. It may be selected only after comparable repetitions use the same workload, topology, durability settings, fault schedule, measurement window, and retained artifacts; best-case throughput is not a selection criterion.

## 8. Selected direction

**No backend winner is selected.** The current direction is to **defer selection** and execute an evidence-driven comparison of alternatives A–D after ADR 0016 supplies accepted admission/scheduler assumptions and the required input evidence. A later evidence-backed amendment may select one implementable backend and isolation contract, but this Gate-A-complete package intentionally records only the approved methodology. It does not infer a backend decision from ADR 0004's historical physical placement.

## 9. Contract effects

A later evidence-backed backend-selection amendment must specify, before implementation-contract documents change:

- physical log backend/layout; durable append, hard-state, fsync, batching, truncation, snapshot, and restart ordering;
- engine-level and physical-device isolation requirements, including reference-topology prerequisites;
- bounded proposal/log/transport queues, admission quotas, and control-path fairness consistent with ADR 0016;
- corruption detection, quarantine, reconciliation, repair, and observability;
- durable-format versioning, migration phases, rollback point, mixed-version restrictions, restore behavior, and operator runbooks; and
- metrics for append acknowledgements, WAL/compaction/stalls, fsync/device queues, cold-range control progress, lag, elections, read readiness, and recovery.

Until then, architecture 05's logical `raftlog/<range_id>` wording and its release-block statement remain authoritative; no API, protobuf, durable-format, operational, or blocker edit is authorized.

## 10. Invariant trace

| ADR 0013 decision item / invariant | Candidate-evaluation location | Affected source documents | Planned evidence IDs |
| --- | --- | --- | --- |
| Append/hard-state durability ordering | §§ 5, 7, 9 | ADR 0004; architecture 03, 05 | LOG-01, LOG-02 |
| Fsync, truncation, snapshot, restart | §§ 5, 7, 9 | architecture 03, 05; fault plan | LOG-02, LOG-03 |
| Cross-range compaction/WAL/stall propagation | §§ 6, 7 | architecture 05, 12; performance methodology | LOG-04 |
| Ack, heartbeat, election, and read-readiness tails | §§ 5, 7 | architecture 03, 12; correctness matrix | LOG-04, LOG-05 |
| Queues, admission, and fairness | §§ 4, 5, 7 | ADR 0016; architecture 12 | LOG-05 |
| Recovery/corruption isolation | §§ 5, 9 | architecture 05; operations recover-failed-replica | LOG-03 |
| Migration and rollback | § 9 | compatibility plan; operations upgrade-and-rollback | LOG-06 |
| Operations/observability and device isolation | §§ 6, 7, 9 | architecture 05, 12; performance methodology | LOG-04, LOG-07 |

## 11. P0 verification specification

| ID | Scenario / injection boundary | Oracle and pass threshold | Required mode / topology | Retained artifacts | State |
| --- | --- | --- | --- | --- | --- |
| LOG-01 | Per-candidate durable append and hard-state ordering; kill/power-loss simulation before/after each persistence boundary | No acknowledged append is forgotten; recovered log, hard state, commit upper bound, and applied state reconcile without gaps or unsafe serving | Three-zone RF=3 reference; candidate-specific durability configuration | binary/config, storage settings, seeds, logs, committed/applied indices, checksums | `planned` |
| LOG-02 | Fsync pressure, log truncation, snapshot creation/install, partial persistence, and restart | Snapshot/log prefix remains valid; no state is applied twice or skipped; restart fails closed on inconsistency | Same topology; each candidate | traces, manifests, fsync/stall metrics, disks/logs after fault | `planned` |
| LOG-03 | Backend/device error, corruption, disk exhaustion, and restart reconciliation | Affected replica quarantines; no corrupt source serves or repairs; valid quorum/snapshot path restores safely | Same topology plus isolated fault targets | fault schedule, quarantine reason, repair history, checksums | `planned` |
| LOG-04 | Hot range under compaction, WAL, fsync, repair, and device pressure while cold range shares node | Compare append-ack, foreground, heartbeat/vote, election, current-term-commit/read-readiness, lag, stalls, and device queues against predefined candidate-neutral thresholds | Three-zone reference; same datasets/workload/repetitions for A–D | harness revision, raw distributions, topology, TLS/config, metrics, traces | `planned` |
| LOG-05 | Hot/cold peer `Exchange` saturation with ADR 0016-compatible bounds and admission | Control traffic and cold-range quorum progress remain bounded; no candidate relies on unbounded queues or contradicts ADR 0016 | RF=3 after ADR 0016 inputs are available | queue/accounting config, ADR 0016 version, traces, latency distributions | `planned` |
| LOG-06 | Candidate migration, rollback before/after irreversible boundary, mixed-version rolling upgrade, and restore | Old/new nodes and recovery tooling either safely interoperate or reject clearly; rollback never creates unreadable or ambiguous state | Three voters, N/N+1 and restore fixtures | format fixtures, versions, migration state, restore logs/checksums | `planned` |
| LOG-07 | Engine versus physical-device isolation comparison | Evidence identifies whether engine-only isolation meets the accepted thresholds or physical isolation is required on the reference topology | Matched device-sharing and isolated-device runs | hardware/storage-class inventory, queue metrics, comparative analysis | `planned` |

## 12. Implementation plan

1. Assign storage/distributed-systems implementation and evidence owners plus an independent evidence assessor for the comparative methodology.
2. Obtain ADR 0016's Gate-B-accepted admission/scheduler contract and applicable evidence before selecting a backend; record the input version and assumptions.
3. Define a reproducible candidate harness with equivalent topology, storage classes, durability configurations, datasets, workloads, fault hooks, metrics, and candidate-neutral pass thresholds.
4. Implement adapters only as needed to evaluate each candidate without changing the authoritative production backend contract.
5. Execute and retain LOG-01 through LOG-07; independently assess safety and performance results.
6. Revise this package with a real selected backend/isolation direction only if the evidence supports it, then obtain the independent decision review required for that amendment.

## 13. Evidence ledger

All evidence is planned. No candidate implementation, benchmark, fault result, or ADR 0016 input evidence is asserted to exist. No evidence state is passing, quarantined, or not applicable.

| Evidence ID | State | Artifact location | Environment / execution date | Result | Owner / reviewer |
| --- | --- | --- | --- | --- | --- |
| ADR-0016 input contract/evidence | `planned` | To be assigned | To be assigned / not executed | Required dependency unresolved | Pending / pending |
| LOG-01 through LOG-07 | `planned` | To be assigned | To be assigned / not executed | No result | Pending / pending |

## 14. Disposition

**Gate-A decision complete on process; backend selection correctly deferred to evidence.** Do not choose a Raft-log backend or I/O-isolation layout until ADR 0016 inputs and the planned comparative durability, fault, recovery, compatibility, and hot/cold-interference evidence are available. Keep ADR 0013 **Proposed**, preserve its storage-format release block. When the comparative evidence exists, the resulting backend selection needs its own independent Gate-A review before it's recorded as the selected direction.
