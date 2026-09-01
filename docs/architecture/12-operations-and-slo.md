# Operations, health, and service objectives

> **Status: proposed operational contract — not yet implemented or measured.** This document states safety and observability requirements, not numerical SLOs; any future objective requires reproducible performance and fault-injection evidence.

Stoneforge is intended to require minimal routine human intervention, but automation is bounded by safety invariants. The system may elect leaders, replace replicas, rebalance placement, split ranges, compact storage, and create snapshots automatically only when the corresponding workflow is authorized, observable, resource-bounded, and safe to resume after a crash.

## Health model

Health is multidimensional; a single process-liveness bit is insufficient.

| Signal | Healthy meaning |
| --- | --- |
| Process liveness | Event loop and watchdog continue to run. |
| Node readiness | Identity, data directory, storage engine, transport, and required metadata access are valid. |
| Range serving | Replica is a current descriptor member and may serve the requested consistency mode. |
| Raft health | Current configuration is known; term, quorum, commit, and apply progress satisfy policy; leader read-readiness is explicit. |
| Storage health | No fatal I/O/checksum error; free-space and compaction reserves exceed hard limits. |
| Control-plane health | Metadata quorum is available and durable workflows can advance. |
| Repair health | Under-replication and operation backlogs remain within objective. |

A node can be live but not ready, and a cluster can serve existing cached data routes while its control plane cannot safely change membership. APIs and dashboards must preserve these distinctions.

## Safety objectives and evidence

The proposed production safety profile is RF=3 data and metadata voters across three verified zones, with placement failing closed when that profile cannot be met. Safety objectives are no acknowledged linearizable-write loss within the declared durability model; no silent descriptor overlap/gap, split-brain membership, or checksum-corruption acceptance; and conservative recovery through verified quorum, snapshot, and placement protocols.

Recovery duration, availability, latency, throughput, range size, snapshot completion, and recovery bandwidth have no numerical objective in this contract. They must be measured under compaction, repair, and failure—not only steady-state point traffic—and retained under the performance methodology before any service commitment is published.

## Automated maintenance classes

| Class | Examples | Mandatory guardrails |
| --- | --- | --- |
| Consensus | elections, leader transfer, log compaction | quorum safety, term/configuration fencing |
| Placement | add learner, promote, remove voter, drain | anti-affinity, capacity reserve, joint consensus |
| Sharding | policy-selected split | replicated split fence, epoch validation, resumable child bootstrap; split trigger remains unresolved |
| Storage | flush, RocksDB compaction, snapshot creation, stale-file cleanup | I/O budgets, disk watermarks, validated successor before deletion |
| Security/configuration | certificate overlap, compatible dynamic settings | audit trail, feature/version gates, rollback or explicit irreversibility |

Every operation has a durable ID, owner/lease, state, retry count, input generation, progress markers, rate limits, and terminal reason. Conflicting operations on one range are serialized. Repeated failure transitions to `NeedsOperator` rather than retrying indefinitely.

## Admission control and pressure handling

Foreground writes, reads, Raft heartbeats, log replication, snapshot transfer, repair, and compaction require separate budgets. Heartbeats, votes, and quorum progress receive priority over bulk appends and snapshot traffic. Peer transport enforces bounded global and per-range queues plus fair scheduling so one hot range cannot starve a cold range sharing the same node pair. [ADR 0016](../adr/0016-resource-limits-and-admission-contract.md) selects a committed versioned resource-limit profile with parser/allocation, ingress, canonical-entry, peer/snapshot, and response enforcement layers. Exact numerical bounds, final rejection wire shape, compatible floor values, and measured scheduler implementation remain non-final. The system begins rejecting or throttling work before disk exhaustion or unbounded queues threaten all hosted ranges, while distinguishing temporary pressure, permanent request-limit violations, and proof-endangering retained-idempotency pressure.

At minimum, expose:

- disk free space, WAL size, L0 file count, compaction debt, stall time, and fsync latency;
- proposal queue depth, commit latency, commit-to-apply lag, elections, leader changes, and time from election to current-term-commit read readiness;
- follower lag, snapshot age/progress, and bytes in flight;
- range size, request rate, hot-key/range indicators, and split queue state;
- under-replicated ranges, topology violations, repair phase, and repair pause reason;
- stale-route, not-leader, retry, timeout, and indeterminate-outcome counts;
- active backup-barrier age, sealed-cut progress, pin count/age/bytes, upload/verification state, and topology operations blocked by an incomplete seal.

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
5. performance and fault observations are reproduced with the [performance methodology](../testing/performance-methodology.md) before any numerical objective is published;
6. alerts and runbooks distinguish safe degradation from data-loss risk;
7. disk exhaustion, checksum corruption, and stalled maintenance fail closed and remain diagnosable; and
8. the idempotency retention and garbage-collection decision is accepted and its P0 expiry, recovery, snapshot, and split-handoff tests pass.
