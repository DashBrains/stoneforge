# Add and drain a node

> **Status: runbook design — not yet implemented.** Node lifecycle commands and automatic placement do not yet exist.

Adding capacity and removing a node use the same conservative membership transition: verify identity and topology, copy to a learner, validate it, promote it through joint consensus, and only then remove an old voter. A drain is not a process shutdown request; it is a durable, observable workflow.

## Add a node

1. Review cluster health. Require metadata quorum, no active restore, no unresolved corruption alert, and enough healthy source replicas for any planned moves.
2. Provision a new, empty durable data directory. Generate a new node ID and cluster-CA-chained peer certificate bound to that ID and the current cluster ID. Obtain a one-time enrollment token through a separately authorized, quorum-backed admin operation; distribute it out of band and never log it. Do not reuse an ID, certificate, token, or disk directory from a retired node.
3. Assign accurate `region`, `zone`, `rack`, and storage labels. Confirm authenticated topology validation recognizes the required distinct zone, the node has repair reserve after the largest eligible range copy, and its protocol/profile version is compatible with the cluster and recovery tooling.
4. Start the node in `Joining`. Verify its mTLS identity, directory-instance binding, disk health, capacity report, and observed metadata restore epoch. The metadata quorum consumes the enrollment token before learner assignment; the token alone never changes membership.
5. Commit registration and learner assignment through a fenced operation. Change the node to `Active` only after identity, endpoint, topology, and committed configuration checks pass. Observe the placement explanation before allowing assignments.
6. Rebalancing uses a durable transition ID: add a non-serving learner, validate snapshot/log catch-up, publish each committed learner/joint/final descriptor phase atomically with its routing epoch, and fence a removed replica only after final configuration. Monitor foreground latency, source/target bandwidth, disk reserve, snapshot checksum, learner applied-index lag, transition reconciliation, and fence state.

A planned `stoneforgectl node join` command would use a separately authorized enrollment-token operation and return an operation ID. It is **not yet implemented**. Retrying an unknown request must query that ID rather than starting a second join.

## Drain a node

### Preconditions

* Metadata retains quorum without the node, or the drain plan includes safe replacement voters first.
* The placement engine identifies an eligible, distinct-failure-domain target for every replica that must move.
* The destination has capacity and repair reserve; the source is readable and checksummed.
* An approved maintenance window accommodates the projected move time and reduced redundancy risk.

### Workflow

1. Create a named drain operation with the node ID, reason, concurrency cap, bandwidth cap, and deadline. Metadata commits the node state as `Draining`, which immediately stops new placements.
2. Generate and review the durable move plan. For each range, display source, target, fault-domain comparison, current RF, source health, estimated bytes, and whether its removal would affect a quorum.
3. Execute moves in small batches. Each target is a non-serving learner, receives a checksummed snapshot/log stream, catches up, and advances through committed joint then final configuration. Publish each phase with its configuration identity, descriptor generation, and routing epoch; do not infer final membership from intent or a matching generation alone.
4. Before removing a source or deleting its local artifacts, check active backup pins. A full-duration backup barrier remains normative; a proposed sealed pin is not a basis for early release before Gate B. Pause automatically when foreground p99 latency, disk reserve, replication lag, metadata health, topology validation, pin preservation, or the disruption budget exceeds a guardrail. Pausing preserves checkpoints; it does not abandon completed safe transitions.
5. Complete only when the node owns no voter or learner replicas, no active copy stream remains, every removal has a durable local fence, and metadata confirms the final configuration/descriptor view for every moved range.
6. Mark the node `Maintenance` or `Tombstoned`, revoke/fence its peer identity and any unused enrollment token as appropriate, then stop the process. Wipe or repurpose disks only after the operation record, fence evidence, pin checks, and a post-drain backup are retained according to policy.

## Cancellation and failure

A drain may be canceled only before a range's final removal from the source. Cancellation changes the node out of `Draining` after outstanding learners are either safely retained or explicitly removed through consensus. It never rolls back a completed safe move just to restore the old layout. If the source fails during drain, stop the drain plan and let failed-replica recovery evaluate each under-replicated range; do not delete or reassign replicas by hand.

## Completion evidence

Save the operation ID, final node state, moved-range list, per-range final membership, exceptions, throughput/guardrail history, and identity-fencing record. Use [Replication and repair](../architecture/07-replication-and-repair.md) for semantics and [Recover a failed replica](recover-failed-replica.md) if a move cannot complete.
