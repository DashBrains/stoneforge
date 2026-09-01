# Replication, reads, and repair

> **Status: design target — not yet implemented.** No distributed replication is present in the current codebase.

A Stoneforge user-data range is a contiguous key interval replicated by a leader-based consensus group. The default replication factor (RF) is three voters, spread across failure domains. A range leader serializes writes; a write is acknowledged only after its log entry is durable on a quorum. This gives a committed write one linearizable outcome despite retries, leader changes, and node failures.

## Request semantics

A client discovers a range descriptor from the [metadata range](06-control-plane.md), then sends a request with the range ID, descriptor generation, routing epoch, cluster ID, restore epoch, deadline, durable session/sequence identity, and request ID.

* **Write:** the leader validates generation, routing/restore epochs, and the complete logical-resource authorization before proposal; it appends the operation with its durable session/sequence identity, waits for quorum durability, applies it in log order, and returns the committed revision. On retry, it authenticates and applies current authorization before releasing a same-identity/same-fingerprint ledger result; a denial conceals record existence, is audited, and is never proposed anew. Within the retained horizon, the range returns the original result rather than applying it twice; after the replicated floor it returns proposed `IDEMPOTENCY_EXPIRED` rather than treating it as new work.
* **Linearizable read:** the leader confirms leadership with a quorum (or uses a valid lease based on the consensus protocol), then serves no older than the committed index.
* **Stale read:** an explicitly opted-in follower read carries its applied revision and staleness estimate. It must never be presented as linearizable.
* **Conditional write:** compare-and-set predicates are evaluated in the replicated state machine, not at the client, and are part of the same committed entry as the mutation.

## Replica lifecycle

A new replica starts as a non-voting learner. It receives a snapshot at a defined log index plus a checksum, then streams subsequent log entries. It becomes eligible for promotion only after it has verified the snapshot, applied through the leader's required index, passed a storage health check, and has a committed operation lease. Joint consensus promotes it; only after the final configuration commit can an old voter be removed.

A replica reports `Healthy`, `Degraded`, `CatchingUp`, `Draining`, `Failed`, or `Tombstoned` to the control plane. `Healthy` means it is a current member, storage checks pass, and its applied index is within the configured lag threshold. It does not mean a node is generally reachable for all ranges.

## Conservative automated repair

The repair controller is intended to automate recovery of under-replicated ranges while preferring durability and stability over speed.

1. Detect a replica as suspect from missed heartbeats and failed peer probes; do not immediately remove it.
2. Confirm with a second observation window and record the evidence in the operation record.
3. Refuse automatic repair if metadata lacks quorum, the range has no write quorum, placement constraints cannot be satisfied, the source replica is not validated, or a conflicting move/drain/restore is active.
4. Reserve one target, add it as learner, copy at a bounded rate, verify digest and applied index, then promote through joint consensus.
5. Remove the failed replica only after the replacement is a voter and the final configuration is committed. Tombstone the old replica identity so stale disks cannot rejoin.

Automation has a per-cluster concurrency cap, per-node ingress/egress limits, per-range retry backoff, and a disruption budget. It pauses when foreground p99 latency or disk headroom crosses configured limits. It never selects a target in the same required failure domain as the only remaining healthy replica. Repeated failures move the operation to `NeedsOperator`; the controller does not churn replicas indefinitely.

## Repair checkpoints and fencing

Each repair operation stores source, target, range generation, snapshot index, byte counts, checksum result, phase, retry count, and a monotonically versioned, durable worker lease. Grant, renewal, revocation, and reassignment are committed metadata transitions. A new worker resumes only from a persisted checkpoint after confirming the same cluster ID and restore epoch. Receivers validate the lease epoch during transfer and again before irreversible snapshot activation, learner promotion, or operation finalization. Node-local copy processes are also fenced by current range assignment and permanent removal/tombstone state. This prevents a late process from completing an obsolete copy after a drain, restore, leadership change, or lease reassignment.

The planned metrics are under-replicated range count, learner catch-up lag, snapshot duration, repair throughput, repair pauses by reason, failed verification count, and time-to-restored-redundancy. Audit logs record why a repair was initiated and any automatic action that was declined.

## Durability assumptions and evidence

Repair preserves quorum, learner catch-up, placement, and verification invariants; it does not assert a numerical restoration objective. Recovery duration, throughput, and foreground impact must be measured and retained using the [performance methodology](../testing/performance-methodology.md) before any service objective is published. The proposed production profile remains RF=3 with one verified-zone voter per range; if no eligible target exists, the range remains visibly under-replicated and the operation requires operator attention.

For recovery workflows, see [recover a failed replica](../operations/recover-failed-replica.md) and [add and drain a node](../operations/add-and-drain-node.md). Failure handling is catalogued in [Failure scenarios](10-failure-scenarios.md).
