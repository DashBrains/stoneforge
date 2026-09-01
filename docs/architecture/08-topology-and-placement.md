# Topology, placement, and node state

> **Status: design target — not yet implemented.** Topology labels, placement, and node lifecycle management are planned behavior.

Stoneforge places metadata voters and data replicas by declared failure domains, not by hostnames or IP address prefixes. A node advertises immutable `nodeId`, a certificate-bound service identity, endpoint(s), capacity, and labels such as `region`, `zone`, `rack`, and `storageClass`. Operators are responsible for accurate labels; the scheduler treats them as assertions and exposes violations rather than attempting to discover physical topology.

## Placement policy

The sole proposed production profile is RF=3 data voters and RF=3 metadata voters across three distinct, verified zones, with one voter per zone and no shared storage for metadata bootstrap. When a required zone is unavailable or labels are missing, duplicate, stale, dishonest, or otherwise unverifiable, placement fails closed: the range remains visibly under-replicated rather than silently placing multiple voters in one zone. Rack or host anti-affinity may be an additional constraint but is not a production replacement for zone independence. One-/two-domain, rack-, host-, and co-located RF=3 modes are development-only and report `UnsafeTopology`. This is Proposed/not implemented under [ADR 0011](../adr/0011-production-topology-profiles.md).

The metadata range has stronger placement requirements: its voters must occupy distinct zones, and a production cluster must not bootstrap all metadata voters on a shared storage system. An operator can use a `maintenance` or `drain` exclusion to prevent new placements on a node, but existing healthy voters move only through the normal learner-and-joint-consensus workflow.

Soft goals balance disk utilization, incoming copy load, and range count. Soft goals never override hard anti-affinity, free-space reserve, protocol compatibility, or operation concurrency limits. Placement decisions include a recorded explanation: selected candidates, excluded candidates, constraints, and current capacity observations.

## Node lifecycle

| State | New placements | Existing replicas | Meaning |
| --- | --- | --- | --- |
| `Joining` | No | N/A | Identity and mTLS enrollment are being validated. |
| `Active` | Yes | Serve normally | Eligible for assigned ranges. |
| `Draining` | No | Move safely | Existing ranges are evacuated at controlled concurrency. |
| `Maintenance` | No | Kept only | No automatic move unless redundancy requires it. |
| `Unavailable` | No | Suspect | Health is insufficient; repair policy decides after confirmation. |
| `Tombstoned` | No | Never serve | Identity is barred from rejoining without an explicit replacement workflow. |

A node transition is committed in metadata, audited, and visible as an operation. The scheduler does not infer `Draining` from process exit, nor treat a restart as a new node. Replacing hardware requires a new node ID, a current metadata-authorized single-use enrollment token, and learner/joint-consensus admission; copying a data directory to a different identity is unsafe.

## Capacity and admission control

Each node reserves space for compaction, snapshots, and repair. A candidate must have enough free capacity for the full range copy plus the configured reserve before it is selected. The controller rejects a repair/move that would consume the last healthy copy's I/O budget or would place a target on a node already handling its configured number of learner streams. Capacity reports are advisory until verified by the receiving node; the final admission check happens at learner creation.

Rebalancing is intentionally slow. It is triggered by sustained imbalance, newly available fault domains, or drain workflows—not transient utilization changes. A cluster-wide byte/s and range-move cap, per-node caps, and latency guardrails prevent rebalancing from turning into a foreground outage.

## Embedded and standalone scope

Local embedded mode has one implicit failure domain and no placement controller. An embedded distributed node participates in the same placement controller as a standalone node and must advertise explicit topology labels before becoming a voter. Packaging never creates an independent failure domain: two embedded replicas in one process or host are correlated and cannot satisfy host-level anti-affinity. A single-node installation in either packaging can be useful for functional testing but has the availability and durability limitations of one host and must surface an `UnsafeTopology` warning rather than report a healthy production quorum.

## Operator visibility

Planned status output shows the topology tree, labels, disk reserve, node state, range counts, ongoing learners, constraint violations, and placement explanation for each range. It must show an unknown or stale capacity observation as unknown; it may not fabricate a safe placement conclusion.

Operational steps are in [Bootstrap](../operations/bootstrap.md) and [Add and drain a node](../operations/add-and-drain-node.md). Transport identity requirements are in [Security and transport](09-security-and-transport.md).
