# Recover metadata quorum

> **Status: runbook design — not yet implemented.** This is a safety-first recovery design. There is no implemented metadata consensus service or recovery CLI.

Loss of metadata quorum is a control-plane emergency. Do not bootstrap a replacement cluster with the same name, force-elect a survivor, edit consensus logs, or delete voter directories. Those actions can create two authorities for the same data ranges.

## Stabilize and assess

1. Freeze membership changes, drains, rebalances, backup deletion, and automated repair. Data ranges that still retain their own quorum may continue under their committed configuration, but no new metadata decision is trusted.
2. Preserve every metadata-voter disk, log, snapshot, certificate, and service log. Capture cluster ID, restore epoch, voter IDs, last known leader, committed/applied indices, term/view, and network evidence.
3. Classify the incident: connectivity/credential issue, process failure, storage failure, or permanent loss. Validate clocks, DNS, TLS trust, firewall changes, and shared dependencies before assuming disk loss.
4. Attempt non-destructive restoration of enough original voters to regain the existing quorum. Start them with their original identities and storage only; observe whether they form a quorum without changing membership.

If original quorum returns, audit the committed configuration, resolve under-replication conservatively, and take a verified metadata backup before resuming automated workflows.

## When original quorum cannot return

Proceed only under declared incident authority and with a validated recovery point. The recovery plan must identify a single authoritative metadata backup manifest, its cluster ID, source restore epoch, cryptographic/checksum verification, backup time, and the explicit recovery point objective (RPO). Choose the newest backup that is demonstrably complete and mutually consistent; newer partial objects are not evidence of authority.

1. Isolate every surviving old node from client and peer networks. Retain disks read-only. This is mandatory to prevent an old quorum fragment from communicating with the recovery cluster.
2. Build clean replacement hosts and generate a **new restore epoch** for the same logical cluster ID, or, where identity compromise is suspected, a new cluster ID with an explicit data migration record. Under explicit operator authorization, issue recovery CA material and genesis-equivalent recovery admission material if existing trust is suspect; otherwise use the preserved operator-controlled cluster CA. Rotate node and administrator credentials. Never recreate authority from an endpoint, an old certificate alone, or a static manifest.
3. Restore the selected metadata snapshot into a new, explicitly designated metadata voter set. Verify manifest digest, state checksum, cluster-CA/token-record schema, session-ledger/resource-profile compatibility, transition/fence records, and backup-pin/manifest records before starting the group.
4. Form the new quorum only from the recovery set. Confirm all voters expose the chosen restore epoch and source backup identity. Fence old node identities and revoke old enrollment material in recovered metadata; any recovery genesis material is consumed in the committed recovery formation and cannot authorize another authority.
5. Reconcile data ranges. A data replica may attach only if its range bounds, configuration identity, descriptor phase, transition/fence state, retained ledger/profile formats, and backup-pin state are compatible with restored metadata and it accepts the new epoch fence. Other replicas are quarantined and recovered through validated snapshot/backup workflows.
6. Keep writes disabled until metadata/data reconciliation is complete, range ownership is unambiguous, supported-format checks pass, and an incident lead approves reopening traffic. Acknowledge the documented RPO gap to stakeholders.

## Prohibited shortcuts

* Do not combine state from multiple metadata snapshots or hand-merge log files.
* Do not reset consensus membership in place on a disk that might later contact old peers.
* Do not reuse certificates or bootstrap credentials that could admit an old process.
* Do not treat a raw data directory as a metadata backup.
* Do not enable automatic repair until the restored control plane is stable and observed.

## Evidence and exit criteria

Record all preserved artifacts, selected/declined manifests and hashes, approval, new restore epoch, identity rotations, range reconciliation decisions, and resulting RPO. Exit emergency mode only after a new metadata backup verifies, at least one controlled data-range read/write test succeeds at the intended quorum semantics, alerting is operational, and the post-incident review identifies root cause and prevention work.

See [Control plane](../architecture/06-control-plane.md), [Backup and restore](backup-and-restore.md), and [Failure scenarios](../architecture/10-failure-scenarios.md).
