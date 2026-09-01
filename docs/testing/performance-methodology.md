# Performance methodology

> **Status: test strategy — not yet implemented.** No distributed performance numbers should be inferred from the current local RocksDB workload.

Performance claims must name topology, durability mode, workload, dataset, failure state, and percentile window. Stoneforge's design target is a strongly consistent system: benchmarks must not trade away quorum durability, linearizable reads, mTLS, checksums, or repair guardrails unless the result is explicitly labelled as a different mode.

## Reference assumptions and evidence status

The planned reference environment is a three-zone standalone cluster with three metadata voters, RF=3 data ranges, independent durable disks, and declared storage/network headroom. These are topology assumptions for comparable experiments, not product objectives, numerical thresholds, or an availability claim. All workload runs, fault campaigns, comparisons, and artifacts in this methodology remain planned.

Any future published service objective must disclose its topology assumptions and exclusions, including loss of quorum, correlated storage/network failure beyond those assumptions, customer-caused overload, planned maintenance, and recovery from an unvalidated backup. A best-case throughput run cannot substitute for the planned safety, failure, and compatibility evidence.

## Decision-package measurement map

No package below has an executed result, numerical gate, or selected backend winner. Each future run retains source/build and harness/analysis versions, candidate/profile/schema/floor identity, topology/packaging, storage and TLS configuration, dataset/workload generator, seed/fault schedule, raw client and node distributions, traces, logs, metrics, snapshots/manifests/checksums as applicable, and the rollback or recovery state.

| Planned IDs | Measurement purpose and candidate-neutral rule | Required compatibility / recovery observation |
| --- | --- | --- |
| BA-P0-01–12 | Measure bootstrap/enrollment latency and rejection/audit paths only as planned operational evidence; never treat reachable endpoints or certificate validity as authority. | Record token/CA schema floor, CA rotation/cutover state, restore epoch, and recovery-authority handling. |
| AR-P0-01–12 | Measure policy evaluation, bundle convergence, cache behavior, revocation handling, audit cost, and full-span/batch authorization under topology change. | Record claim/policy/replay-binding floor and downgrade behavior; redacted traces must not contain credentials, values, or retained results. |
| RLP-P0-01–13 | Measure ledger/profile amplification, queue pressure, admission cost, GC behavior, retry paths, and hot/cold fairness without selecting a numerical limit. | Record ledger/profile versions, effective-limit inputs, session/floor state, snapshot/restore compatibility, and rollback point. |
| STM-P0-01–08 | Measure evidence refresh, local evidence age reporting, apply lag, invalidations, and reject-not-weaken behavior; no metric may be labelled value age. | Record evidence metadata kind/presence and mixed-version interpretation of missing or unknown metadata. |
| P0-TR-01–08 | Measure phase-publication/reconciliation and routing-cache churn under concurrent topology work, without inventing a universal throughput target. | Record descriptor/epoch/intent schema floors, restore epoch, allocator state, and rollback boundary. |
| P0-BK-01–10 | Measure cut/seal/upload/verification/cleanup behavior and foreground/topology interaction while retaining the original-cut safety oracle. | Record backup format, pin/manifest state, key-reference compatibility, restore validation, and early-release fallback to full-duration barrier. |
| LOG-01–07 | Compare A–D only with matched topology, storage class, durability configuration, dataset, workload, fault schedule, measurement window, repetitions, and artifact bundle. Evaluate tails, control-path delay, recovery, migration, rollback, and operator burden; select neither a backend nor a device layout here. | Record candidate format/tool versions, protocol floor, migration/recovery state, old-tool restore behavior, and clear unsafe-start rejection. |

The [technology evaluations](../evaluations/README.md) and [persistence-integration handoff](../evaluations/rocksdb-and-raft-persistence-integration.md) record candidate source facts and future spike requirements. That research is not a candidate run, comparable result, numerical threshold, backend winner, or `LOG-01`–`LOG-07` evidence.

## Workload design

Benchmark fixed-size and realistic distributions separately: point reads, linearizable reads, explicitly stale reads, puts, deletes, conditional writes, range scans if supported, and mixed read/write workloads. Vary key cardinality, value size, hot-key skew, concurrency, request deadlines, and dataset size relative to memory. Precondition datasets to steady state, including compaction behavior; do not report a cold empty-store result as sustained performance.

For each run, report client-observed throughput; p50/p95/p99/p99.9 latency; timeout/error/retry rate; global and per-range queueing; heartbeat/vote delay; leader changes; election-to-current-term-commit and linearizable-read-readiness time; replication lag; disk IOPS/queue depth; CPU, memory, GC/runtime pauses; network throughput; and metadata lookup cache behavior. Use synchronized clocks and record exact binary/configuration, machine type, topology labels, storage class, TLS configuration, and random seed.

### Control-plane churn workload

Exercise concurrent descriptor publication, learner catch-up/promotion/removal, split finalization, node drains, and node-lifecycle updates while normal data traffic continues. Measure metadata commit latency and queue depth, durable-operation backlog, time ranges remain under-replicated, client stale-route rate, and routing-cache churn. Retain the single metadata range and global routing epoch for V1 unless measured results fail a later evidence-backed SLO on the reference topology; do not substitute an invented universal operations-per-second threshold for that evidence.

## Steady-state and degraded tests

Measure at least these states:

1. healthy RF=3, no maintenance;
2. one data follower unavailable, with safe repair paused and then active;
3. active bounded repair during foreground load;
4. node drain with controlled moves;
5. metadata follower unavailable and metadata leader transfer;
6. backup creation with foreground workload, recording full barrier duration, blocked topology-operation latency/backlog, and foreground impact;
7. certificate rotation and a compatible mixed-version rollout;
8. a hot range saturating AppendEntries while a cold range shares the same peer `Exchange`, under connection-window and CPU pressure; and
9. cross-range compaction, WAL, fsync, and repair pressure while measuring Raft acknowledgement p99/p99.9, heartbeat/election delay, election-to-current-term-commit/read-readiness time, replication lag, write stalls, and device queues for an otherwise cold range; and
10. requests at and near every proposed ADR-0016 size/count boundary while measuring validation cost, encoded/log/WAL/snapshot amplification, memory peaks, rejection latency, and cold-range control progress.

Never include no-quorum throughput in an availability result as if it were successful service. Separate foreground SLO measurements from background-copy throughput. Repair tests must show the configured rate cap, latency guardrail behavior, under-replication duration, and impact on source/target nodes.

## Execution discipline

Warm up until latency and compaction reach stable behavior, then measure long enough to capture scheduled and tail effects. Use the future test program’s declared independent repetitions and report distributions rather than a best run. Change one primary variable per comparison. Inject failures at known times and align client, node, and consensus traces by request ID and monotonic time.

A result is invalid if it lacks a quorum-ack durability configuration, skips mTLS in a standalone claim, omits error samples, uses an unrepresentative dataset without disclosure, or suppresses guardrails to increase throughput. Raw data, harness version, configuration, and analysis scripts should be retained with the result so another operator can reproduce it.

Performance gates complement, never replace, the safety oracles in [Correctness matrix](correctness-matrix.md) and [Fault injection plan](fault-injection-plan.md). Operational recovery objectives are described in [Backup and restore](../operations/backup-and-restore.md).
