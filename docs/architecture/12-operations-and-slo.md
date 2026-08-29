# Operations, health, and service objectives

> **Status: proposed operational contract — not yet implemented or measured.** Numeric targets are design inputs until validated by the performance and fault-injection plans.

Stoneforge is intended to require minimal routine human intervention, but automation is bounded by safety invariants. The system may elect leaders, replace replicas, rebalance placement, split ranges, compact storage, and create snapshots automatically only when the corresponding workflow is authorized, observable, resource-bounded, and safe to resume after a crash.

## Health model

Health is multidimensional; a single process-liveness bit is insufficient.

| Signal | Healthy meaning |
| --- | --- |
| Process liveness | Event loop and watchdog continue to run. |
| Node readiness | Identity, data directory, storage engine, transport, and required metadata access are valid. |
| Range serving | Replica is a current descriptor member and may serve the requested consistency mode. |
| Raft health | Current configuration is known; term, quorum, commit, and apply progress satisfy policy. |
| Storage health | No fatal I/O/checksum error; free-space and compaction reserves exceed hard limits. |
| Control-plane health | Metadata quorum is available and durable workflows can advance. |
| Repair health | Under-replication and operation backlogs remain within objective. |

A node can be live but not ready, and a cluster can serve existing cached data routes while its control plane cannot safely change membership. APIs and dashboards must preserve these distinctions.

## Initial service-objective inputs

These targets require benchmark and chaos validation before becoming commitments:

- replication factor three for metadata and normal data ranges;
- tolerance of one voter or one failure-domain loss while quorum remains;
- no acknowledged linearizable write loss within the documented fsync/filesystem model;
- automatic leader recovery after one leader loss, with recovery time measured by deterministic and process-level tests;
- restoration of a single lost replica to full redundancy within 60 minutes for 99% of eligible incidents;
- control-plane monthly availability design target of 99.95%, excluding quorum loss and declared maintenance;
- zero silent descriptor overlap/gap, split-brain membership, or checksum-corruption acceptance.

Latency percentiles, throughput, maximum range size, snapshot completion time, and recovery bandwidth remain open capacity-planning parameters. They must be measured under compaction, repair, and failure—not only steady-state point traffic.

## Automated maintenance classes

| Class | Examples | Mandatory guardrails |
| --- | --- | --- |
| Consensus | elections, leader transfer, log compaction | quorum safety, term/configuration fencing |
| Placement | add learner, promote, remove voter, drain | anti-affinity, capacity reserve, joint consensus |
| Sharding | size-triggered split | replicated split fence, epoch validation, resumable child bootstrap |
| Storage | flush, RocksDB compaction, snapshot creation, stale-file cleanup | I/O budgets, disk watermarks, validated successor before deletion |
| Security/configuration | certificate overlap, compatible dynamic settings | audit trail, feature/version gates, rollback or explicit irreversibility |

Every operation has a durable ID, owner/lease, state, retry count, input generation, progress markers, rate limits, and terminal reason. Conflicting operations on one range are serialized. Repeated failure transitions to `NeedsOperator` rather than retrying indefinitely.

## Admission control and pressure handling

Foreground writes, reads, Raft heartbeats, log replication, snapshot transfer, repair, and compaction require separate budgets. Heartbeats and quorum progress receive priority over bulk snapshot traffic. The system begins rejecting or throttling work before disk exhaustion or unbounded queues threaten all hosted ranges.

At minimum, expose:

- disk free space, WAL size, L0 file count, compaction debt, stall time, and fsync latency;
- proposal queue depth, commit latency, commit-to-apply lag, elections, and leader changes;
- follower lag, snapshot age/progress, and bytes in flight;
- range size, request rate, hot-key/range indicators, and split queue state;
- under-replicated ranges, topology violations, repair phase, and repair pause reason;
- stale-route, not-leader, retry, timeout, and indeterminate-outcome counts;
- active backup-barrier age and topology operations blocked by that barrier.

Metrics with range IDs require cardinality controls and targeted diagnostics; cluster-wide dashboards should aggregate by node, role, state, and severity.

## Operator controls

Automation must support authenticated, audited controls to:

- pause/resume a class of maintenance;
- drain or place a node in maintenance;
- transfer range leadership;
- inspect range descriptor/configuration history;
- trigger or cancel an operation when its state is still reversible;
- quarantine a replica;
- initiate backup/restore and compatible upgrade workflows;
- place conservative cluster-wide concurrency limits.

There is no general-purpose “force healthy” or “ignore quorum” control. Quorum-loss recovery is a separate evidence-driven disaster procedure described in [recover metadata quorum](../operations/recover-metadata-quorum.md).

## Operational readiness gate

Stoneforge must not claim production readiness until:

1. every safety invariant maps to automated tests in the [correctness matrix](../testing/correctness-matrix.md);
2. failure scenarios pass the [fault-injection plan](../testing/fault-injection-plan.md);
3. backup restore and metadata recovery have been rehearsed from independent artifacts;
4. rolling upgrades satisfy the [compatibility plan](../testing/compatibility-plan.md);
5. performance objectives are reproduced with the [performance methodology](../testing/performance-methodology.md);
6. alerts and runbooks distinguish safe degradation from data-loss risk;
7. disk exhaustion, checksum corruption, and stalled maintenance fail closed and remain diagnosable; and
8. the idempotency retention and garbage-collection decision is accepted and its P0 expiry, recovery, snapshot, and split-handoff tests pass.
