# Correctness matrix

> **Status: test strategy — not yet implemented.** The matrix is the acceptance plan for the planned distributed system, not a report of existing test coverage.

Every row requires deterministic automation where possible, a safety assertion stronger than “the test completed,” and retained diagnostic artifacts: seed, topology, event trace, operation IDs, committed/applied indices, and checksums. Local embedded tests cover single-node semantics. Distributed claims require real multi-node execution and must run against standalone nodes, embedded distributed nodes, and at least one mixed-packaging topology.

| Area | Scenario | Oracle / invariant | Required mode | Priority |
| --- | --- | --- | --- | --- |
| Metadata | Concurrent descriptor updates and leader loss | One linearizable order; generation never regresses; no overlapping live ranges. | 3+ metadata voters | P0 |
| Metadata | Retry after unknown admin response | Same request ID yields one operation/result, never duplicate membership change. | Standalone | P0 |
| Data writes | Leader crash before/after quorum commit | Acknowledged writes appear once; uncertain outcomes replay once within the retained horizon or return the accepted explicit post-expiry outcome. | RF=3 | P0 |
| Data reads | Partitioned leader and follower | Linearizable reads never return below committed revision; stale reads declare revision/staleness. | RF=3 | P0 |
| API conformance | Unspecified read mode/direction and invalid staleness bounds | Server rejects with `INVALID_ARGUMENT`; it never silently chooses a consistency level. | gRPC | P0 |
| Atomic batch | Predicate failure at each operation position with crash/retry injection | No batch mutation applies; retry with the same idempotency key returns the same outcome within the retained horizon. | RF=3 | P0 |
| Idempotency | Expiry boundary, replicated GC, restart, leader change, snapshot installation, and split handoff | Retained retries resolve once; expired proof returns the accepted explicit outcome; GC and split never silently reapply an uncertain mutation. | RF=3 | P0 |
| Split reads | Point reads and scans in every mode around fence commit and child publication | Pre-publication reads use only the fenced parent view and satisfy their mode; post-publication parent returns `RANGE_MOVED`; scans never silently cross ownership. | RF=3 | P0 |
| Membership | Learner promotion/removal | Old voter remains until new voter catches up and final config commits. | RF=3 | P0 |
| Repair | Single failed replica | Automated repair restores RF without copying from invalid source or violating placement. | 3 zones | P0 |
| Repair | Flapping node / repeated copy failure | Backoff, concurrency cap, and `NeedsOperator` stop churn. | RF=3 | P1 |
| Placement | No eligible fault domain | Range remains visibly under-replicated; scheduler does not weaken hard anti-affinity. | 2 zones for RF=3 | P0 |
| Security | Wrong CA, wrong cluster ID, revoked node | mTLS/authz rejects before replication or admin mutation. | Standalone | P0 |
| Authorization | Client namespace/span policy across split/move; unassigned peer replication/snapshot attempt | Logical client grants survive routing changes without widening; traffic outside the authorized span or peer assignment is rejected. | RF=3 with mTLS | P0 |
| Transport | gRPC timeout/retry | Deadlines bound work; only declared idempotent requests retry; writes deduplicate within the retained horizon and never silently restart after expiry. | Standalone | P0 |
| Backup | Complete backup and independent validation | Manifest and all referenced objects validate and represent one consistent cut. | Standalone | P0 |
| Backup availability | Slow upload while split/move/repair is requested | The currently specified barrier visibly blocks conflicting topology transitions until verification completes; barrier age and blocked work remain observable. | Standalone | P1 |
| Restore | Restore after total control-plane loss | New restore epoch fences old nodes; recovered state matches manifest; RPO is explicit. | Isolated recovery | P0 |
| Upgrade | N-to-N+1 mixed version | Old protocol floor preserves service until an explicit compatible bump. | Standalone | P0 |
| Resource control | Repair under foreground load | Copy limits and latency guardrails pause work without unsafe membership changes. | RF=3 | P1 |
| Error conformance | Admission-control rejection | Returns `RETRY_LATER`/`UNAVAILABLE` and advisory `retry_after_ms` when available; no silent retry or mode change. | gRPC | P1 |
| State reconciliation | Cross-product of node, replica membership, replica health, range lifecycle, and operation state | Each axis changes only through its owner; restart/resume and `NEEDS_OPERATOR` never infer resource completion from a workflow state. | RF=3 | P0 |
| Local embedded | Local restart and export/import boundary | Single-node limitations are surfaced; no quorum semantics are claimed. | Local embedded | P1 |
| Embedded distributed | Join, mTLS, topology, resource pressure, and shutdown in a mixed cluster | Same consensus/wire semantics as standalone; host lifecycle cannot bypass fencing or lose acknowledged writes. | Mixed standalone/embedded RF=3 | P0 |

## Test methods

Use a reference state machine or sequential history checker for key-value operations, including conditional writes and idempotency tokens. For consensus tests, capture the committed log prefix and assert that any two committed histories are prefix-compatible. For range maps, validate sorted bounds, no gaps/overlaps, descriptor-generation monotonicity, and no request accepted by a non-member after a finalized configuration change.

Property tests should generate operations, retries, leader changes, partitions, drains, and restarts with a reproducible seed. Model-based tests should compare observed outcomes to a small executable model of metadata/range state. End-to-end tests must exercise actual gRPC/mTLS paths rather than mocked authorization.

## Exit gates

P0 tests block release and any claim of distributed correctness. A test may be quarantined only with a documented defect, owner, expiry, and a compensating release restriction; a flaky failure is not silently retried into success. The implementation is not production-ready until P0 coverage passes under repetition and the fault scenarios in [Fault injection plan](fault-injection-plan.md) demonstrate their stated safety boundaries.

SLO-oriented tests and environment controls are defined in [Performance methodology](performance-methodology.md); version coverage is defined in [Compatibility plan](compatibility-plan.md).
