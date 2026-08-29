# Fault injection plan

> **Status: test strategy — not yet implemented.** These experiments must be built before automated repair or distributed-recovery claims ship.

Fault injection validates that Stoneforge fails closed at the right boundary. Every experiment has a seeded scenario, a bounded duration, a cleanup/recovery step, and assertions over client history, metadata records, consensus membership, range checksums, and audit events. Run destructive cases in isolated test clusters only.

## Fault catalogue

| Fault | Injection point | Expected result | Must never happen |
| --- | --- | --- | --- |
| Kill data leader | After append, before and after quorum ack | Election or retry resolves to one committed history. | Lost acknowledged write or duplicate request-ID application. |
| Idempotency expiry and GC interruption | Before/after replicated watermark, dedup deletion, restart, snapshot install, and split handoff | Retained identities replay once; expired proof returns the accepted explicit outcome; successor ownership is deterministic. | Silent reapplication, premature proof deletion, or conflicting parent/child result. |
| Split-fence read race | Fence commit, child readiness, directory publication, stale-parent retry, and scan continuation | Each read mode satisfies its normal contract against the fenced parent before publication; afterward the parent returns `RANGE_MOVED`. | Read from two owners, mode downgrade, or scan silently crossing to children. |
| Partition minority | Peer network / gRPC stream | Majority continues; minority rejects writes/membership. | Two sides accept divergent writes. |
| Drop/delay metadata RPCs | Client and peer transport | Deadline, forwarding, and clear quorum alarms. | Blind retries create duplicate control-plane changes. |
| Disk I/O error / checksum corruption | WAL, snapshot, state file | Quarantine bad replica; repair only from validated source. | Corrupt snapshot becomes voter or source of truth. |
| Full disk | Source/target/metadata storage | Admission stops copies; alerts occur before unsafe exhaustion. | Delete last recovery artifact or acknowledge undurable entry. |
| Kill repair worker | Snapshot chunk and promotion phases | Lease expiry fences worker; successor resumes from safe checkpoint. | Obsolete worker finalizes membership. |
| Flap node identity/connectivity | Restart/TLS/network | Backoff and `NeedsOperator` prevent churn. | Repeated unsafe add/remove cycles. |
| Clock skew / lease expiry | Node clock or test clock | Lease-dependent work stops conservatively; skew alarms fire. | Expired worker continues destructive work. |
| Certificate mismatch/revocation | TLS handshake | Authentication fails and audit signal appears. | Wrong-cluster or unauthorized peer replicates data. |
| Authorization across routing change | Namespace/span boundary, split/move publication, policy-cache refresh, and unassigned peer RPC | Client authority remains over the same logical keys; unassigned peer traffic is denied and audited. | Split widens a grant, move revokes a valid grant, or unassigned peer replicates/installs snapshot. |
| Metadata quorum loss | Stop/partition voters | Mutations and automatic repair halt; evidence remains. | Force election or silent new authority. |
| Object-store partial write/read corruption | Backup upload/download | Manifest remains incomplete or validation fails. | Backup marked usable without all verified objects. |
| Slow backup under topology demand | Upload/verification while split, move, repair, or restore is requested | Current full-duration barrier blocks conflicting work visibly; age, backlog, and availability impact are measured. | Conflicting transition passes the barrier or blocked work becomes invisible. |
| Operation lease/cancellation interruption | Workflow state commit, lease expiry, cancellation, restart, and `NEEDS_OPERATOR` transition | One lease owner resumes from durable progress; operation state and resource state reconcile independently. | Terminal operation state fabricates uncommitted membership/range/node completion. |
| Restore-old-node contact | Network re-enable after restore | Epoch/identity fence rejects stale process. | Old process writes into restored cluster. |
| Mixed-version incompatibility | Upgrade harness | Protocol floor blocks unsafe transition. | Older node interprets unknown durable state. |

## Campaign design

Start with deterministic unit hooks at consensus, storage, transport, scheduler, and backup boundaries. Add process-level tests that use real gRPC/mTLS and controllable network namespaces or a proxy. Finally run randomized “nemesis” campaigns over a three-zone RF=3 topology with concurrent reads/writes, drains, backups, and repairs.

Inject one fault first, then bounded combinations such as a leader failure during snapshot copy, target-disk exhaustion during drain, and metadata leader change during backup manifest commit. Combinations must be selected deliberately; random chaos without an oracle is not coverage.

## Oracles and stopping rules

Continuously check linearizable history for operations that request it, request-ID uniqueness, state-machine checksum agreement among members at the same revision, metadata range-map invariants, active-operation lease uniqueness, placement constraints, and backup manifest closure. On an invariant failure, stop the campaign, preserve disks/logs/traces, and prevent automatic cleanup from overwriting evidence.

For repair experiments, measure time under-replicated, bytes copied, retry count, guardrail pauses, and whether placement remained compliant. For metadata recovery, require a manual approval simulation and validate that the post-restore epoch rejects every pre-restore process. A test that needs manual recovery must explicitly record expected operator steps.

Map every campaign to the [Correctness matrix](correctness-matrix.md) and [Failure scenarios](../architecture/10-failure-scenarios.md). New automated remediation cannot be enabled by default until its fault cases pass repeatedly and the controller's refusal paths are tested as thoroughly as its action paths.
