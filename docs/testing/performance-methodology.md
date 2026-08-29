# Performance methodology

> **Status: test strategy — not yet implemented.** No distributed performance numbers should be inferred from the current local RocksDB workload.

Performance claims must name topology, durability mode, workload, dataset, failure state, and percentile window. Stoneforge's design target is a strongly consistent system: benchmarks must not trade away quorum durability, linearizable reads, mTLS, checksums, or repair guardrails unless the result is explicitly labelled as a different mode.

## Reference assumptions and provisional objectives

The initial planning baseline is a three-zone standalone cluster, three metadata voters, RF=3 data ranges, independent durable disks, median inter-zone RTT under 2 ms, p99 under 10 ms, and sustained disk/network headroom for one concurrent repair stream per node. Under those assumptions, preliminary objectives to validate—not promises—are:

* 99.95% monthly control-plane availability while metadata quorum remains available;
* 99.9% successful linearizable reads/writes within 50 ms at the reference load;
* 99% restoration of a single lost RF=3 replica within 60 minutes where a healthy source and eligible target exist;
* 15-minute RPO and 4-hour RTO only for a tested backup cadence and reference recovery volume.

Any published SLO must state exclusions: loss of a quorum, correlated storage/network failure beyond topology assumptions, customer-caused overload, planned maintenance, and recovery from an unvalidated backup. SLOs are reviewed after failure-injected and production-like evidence, not after a best-case throughput run.

## Workload design

Benchmark fixed-size and realistic distributions separately: point reads, linearizable reads, explicitly stale reads, puts, deletes, conditional writes, range scans if supported, and mixed read/write workloads. Vary key cardinality, value size, hot-key skew, concurrency, request deadlines, and dataset size relative to memory. Precondition datasets to steady state, including compaction behavior; do not report a cold empty-store result as sustained performance.

For each run, report client-observed throughput; p50/p95/p99/p99.9 latency; timeout/error/retry rate; queueing; leader changes; replication lag; disk IOPS/queue depth; CPU, memory, GC/runtime pauses; network throughput; and metadata lookup cache behavior. Use synchronized clocks and record exact binary/configuration, machine type, topology labels, storage class, TLS configuration, and random seed.

### Control-plane churn workload

Exercise concurrent descriptor publication, learner catch-up/promotion/removal, split finalization, node drains, and node-lifecycle updates while normal data traffic continues. Measure metadata commit latency and queue depth, durable-operation backlog, time ranges remain under-replicated, client stale-route rate, and routing-cache churn. Retain the single metadata range and global routing epoch for V1 unless measured results fail an accepted SLO on the reference topology; do not substitute an invented universal operations-per-second threshold for that evidence.

## Steady-state and degraded tests

Measure at least these states:

1. healthy RF=3, no maintenance;
2. one data follower unavailable, with safe repair paused and then active;
3. active bounded repair during foreground load;
4. node drain with controlled moves;
5. metadata follower unavailable and metadata leader transfer;
6. backup creation with foreground workload, recording full barrier duration, blocked topology-operation latency/backlog, and foreground impact;
7. certificate rotation and a compatible mixed-version rollout.

Never include no-quorum throughput in an availability result as if it were successful service. Separate foreground SLO measurements from background-copy throughput. Repair tests must show the configured rate cap, latency guardrail behavior, under-replication duration, and impact on source/target nodes.

## Execution discipline

Warm up until latency and compaction reach stable behavior, then measure long enough to capture scheduled and tail effects. Run at least three independent repetitions and report distributions, not the best run. Change one primary variable per comparison. Inject failures at known times and align client, node, and consensus traces by request ID and monotonic time.

A result is invalid if it lacks a quorum-ack durability configuration, skips mTLS in a standalone claim, omits error samples, uses an unrepresentative dataset without disclosure, or suppresses guardrails to increase throughput. Raw data, harness version, configuration, and analysis scripts should be retained with the result so another operator can reproduce it.

Performance gates complement, never replace, the safety oracles in [Correctness matrix](correctness-matrix.md) and [Fault injection plan](fault-injection-plan.md). Operational recovery objectives are described in [Backup and restore](../operations/backup-and-restore.md).
