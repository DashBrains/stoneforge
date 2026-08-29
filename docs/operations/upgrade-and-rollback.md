# Upgrade and rollback

> **Status: runbook design — not yet implemented.** Version negotiation, feature gates, and administration commands described here are future work.

Upgrades preserve a serving quorum and never rely on a binary rollback to undo a committed storage-format or consensus-protocol change. The compatible rollout unit is one node at a time for a three-voter metadata range, with data-node concurrency bounded by the current redundancy and disruption budget.

## Before the rollout

1. Review release notes, the [compatibility plan](../testing/compatibility-plan.md), known migration boundaries, dependency changes, and the supported upgrade path. Confirm both current and target versions support the intended protocol overlap.
2. Verify metadata quorum, healthy range replication, no active restore, no unresolved storage corruption, acceptable repair backlog, valid backups, and tested restore access.
3. Take and independently validate a pre-upgrade backup manifest. Record cluster ID, restore epoch, current protocol floor, node versions, metadata leader, range health, and baseline latency/error metrics.
4. Define success and abort criteria: error rate, p99 latency, leader churn, replication lag, disk growth, certificate errors, and a rollout soak period. Set repair/rebalance concurrency conservatively or pause nonessential movement.

## Rolling upgrade

1. Upgrade a non-voting or canary node first where possible. Confirm mTLS interoperability, gRPC protocol negotiation, metrics, and no unexpected descriptor or request-id errors.
2. Upgrade one data replica at a time per range. Wait for it to rejoin, catch up, pass checksum/storage checks, and remain stable before proceeding. Never deliberately take down enough voters to remove the range's write quorum.
3. Upgrade metadata followers one at a time. Allow leadership transfer away from the node being restarted when supported. Keep a majority on compatible, healthy versions; do not simultaneously restart multiple metadata voters.
4. Upgrade the metadata leader last or transfer leadership in a controlled manner. Observe commit latency and leader changes after each step.
5. Keep the cluster's protocol/format floor at the old compatible level throughout the mixed-version phase. Enable new features only after all required nodes run the target version, the soak period passes, and a separately audited metadata change raises the floor.

All node restarts and protocol-floor changes must create auditable operation records. A timeout is resolved by querying the operation ID rather than repeating state transitions.

## Rollback

If a canary or rolling node fails health checks before an irreversible migration, stop the rollout, preserve evidence, and return that node to the last compatible binary/configuration. Rollback is performed one node at a time and must maintain metadata and data quorums. Do not downgrade a node that has written a format or negotiated a protocol below the older binary's supported floor.

After the cluster-wide protocol or storage-format floor is raised, binary rollback is not assumed safe. Use forward remediation, a compatible hotfix, or restore from a verified pre-change backup into a fenced recovery environment. The release process must label such a boundary prominently before operators approve it.

## Configuration and certificate changes

Treat dynamic configuration and trust rotation as independent, reversible changes where possible. Stage a configuration with validation, canary it, observe it, then roll it across nodes. For certificates, maintain trust overlap, rotate leaves, validate peer connectivity, and remove old trust only after all nodes/workloads have moved. Emergency trust removal may fence nodes and must be planned as a quorum-affecting operation.

## Completion and evidence

Declare completion only when all nodes report the target version; no mixed-version incompatibility warnings remain; protocol floor changes, if any, are committed; backups and restore probes succeed; and SLO signals remain within the predefined envelope through soak. Retain rollout timeline, node/version map, operation IDs, metrics comparison, and deviations for the post-change review. Related transport details are in [Security and transport](../architecture/09-security-and-transport.md).
