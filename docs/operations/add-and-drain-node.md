# Add and drain a node

> **Status: runbook design — not yet implemented.** Node lifecycle commands and automatic placement do not yet exist.

Adding capacity and removing a node use the same conservative membership transition: verify identity and topology, copy to a learner, validate it, promote it through joint consensus, and only then remove an old voter. A drain is not a process shutdown request; it is a durable, observable workflow.

## Add a node

1. Review cluster health. Require metadata quorum, no active restore, no unresolved corruption alert, and enough healthy source replicas for any planned moves.
2. Provision a new, empty durable data directory. Generate a new node ID and a peer certificate bound to that ID and the current cluster ID. Do not reuse an ID, certificate, or disk directory from a retired node.
3. Assign accurate `region`, `zone`, `rack`, and storage labels. Confirm the node has repair reserve after the largest eligible range copy and that its protocol version is accepted by the cluster.
4. Start the node in `Joining`. Verify its mTLS identity, clock, disk health, capacity report, and observed metadata restore epoch.
5. Commit its registration in metadata, changing it to `Active` only after the identity and endpoint checks pass. Observe the placement explanation before allowing automated assignments.
6. Let rebalancing add at most the configured number of learners. Monitor foreground latency, source/target bandwidth, disk reserve, snapshot checksum, and learner applied-index lag.

A planned `stoneforgectl node join` command would return a request and operation ID. It is **not yet implemented**. Retrying an unknown request must query that ID rather than starting a second join.

## Drain a node

### Preconditions

* Metadata retains quorum without the node, or the drain plan includes safe replacement voters first.
* The placement engine identifies an eligible, distinct-failure-domain target for every replica that must move.
* The destination has capacity and repair reserve; the source is readable and checksummed.
* An approved maintenance window accommodates the projected move time and reduced redundancy risk.

### Workflow

1. Create a named drain operation with the node ID, reason, concurrency cap, bandwidth cap, and deadline. Metadata commits the node state as `Draining`, which immediately stops new placements.
2. Generate and review the durable move plan. For each range, display source, target, fault-domain comparison, current RF, source health, estimated bytes, and whether its removal would affect a quorum.
3. Execute moves in small batches. Each target is a learner, receives a checksummed snapshot/log stream, catches up, and is promoted via joint consensus before the source replica is removed.
4. Pause automatically when foreground p99 latency, disk reserve, replication lag, metadata health, or the disruption budget exceeds the configured guardrail. Pausing preserves checkpoints; it does not abandon completed safe transitions.
5. Complete only when the node owns no voter or learner replicas, no active copy stream remains, and metadata confirms a current descriptor generation for every moved range.
6. Mark the node `Maintenance` or `Tombstoned`, revoke/fence its peer identity as appropriate, then stop the process. Wipe or repurpose disks only after the operation record and a post-drain backup are retained according to policy.

## Cancellation and failure

A drain may be canceled only before a range's final removal from the source. Cancellation changes the node out of `Draining` after outstanding learners are either safely retained or explicitly removed through consensus. It never rolls back a completed safe move just to restore the old layout. If the source fails during drain, stop the drain plan and let failed-replica recovery evaluate each under-replicated range; do not delete or reassign replicas by hand.

## Completion evidence

Save the operation ID, final node state, moved-range list, per-range final membership, exceptions, throughput/guardrail history, and identity-fencing record. Use [Replication and repair](../architecture/07-replication-and-repair.md) for semantics and [Recover a failed replica](recover-failed-replica.md) if a move cannot complete.
