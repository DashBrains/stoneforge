# API error model

> **Status: Proposed and unimplemented.** The protobuf contracts and every reason token below are non-final design material. They do not freeze generated bindings, numeric limits, status mappings, retry semantics, or a stable reason vocabulary.

This document describes the intended shape of application-level gRPC failures while Gate-B implementation evidence is absent. A client must always use the enclosing gRPC status, caller deadline, cancellation, and its own safety policy; it must not parse diagnostic text or assume that an unrecognized token has a durable meaning.

## Proposed envelope

A failed RPC is expected to return a non-OK gRPC status. A future implementation may attach `google.rpc.Status`/`ErrorInfo` or an additive Stoneforge detail. Human-readable messages are diagnostic only. Any detail vocabulary remains additive and non-final.

Where disclosure is safe, a future detail may carry an advisory current route (`range_id`, descriptor generation, routing epoch, restore epoch, configuration identity, phase, and serving/fence state), a validated leader hint, an operation/transition/backup identifier, a retry hint for genuinely temporary pressure, policy revision state, or a resource-profile dimension. Hints never establish authority, authorize a retry, or replace cluster-CA/cluster-ID validation.

## Proposed classifications

| Candidate token | Candidate gRPC class | Intended treatment |
| --- | --- | --- |
| `RANGE_MISMATCH`, `NOT_LEADER`, `FENCED_REPLICA`, `TRANSITION_CONFLICT` | `FAILED_PRECONDITION` | Refresh validated route/configuration state or query the existing operation. Do not issue a different membership change merely because a response was lost. |
| `RETRY_LATER`, `POLICY_EVIDENCE_UNAVAILABLE` | `UNAVAILABLE` | Temporary only. Back off within the caller budget; mutations are not proposed while policy-currentness evidence is unavailable. |
| `STALE_READ_UNAVAILABLE`, `CLUSTER_UNAVAILABLE` | `UNAVAILABLE` | Retry elsewhere only if the selected consistency mode and caller budget allow it. Never silently weaken a read. |
| `CONDITION_FAILED` | `ABORTED` | Recompute only if application semantics permit. A standalone compare-and-set may instead return `applied=false`. |
| `IDEMPOTENCY_CONFLICT`, `IDEMPOTENCY_EXPIRED`, `IDEMPOTENCY_RETENTION_PRESSURE` | To be selected | Equal durable session/sequence identities require the original semantic fingerprint. Retired proof must not be applied anew; proof pressure is not ordinary overload. |
| `RESOURCE_LIMIT_EXCEEDED` | To be selected | A permanent encoded/request-shape rejection. An unchanged request is not retried; splitting is permitted only when documented to preserve atomicity and semantics. No limit values are specified here. |
| `UNAUTHORIZED`, `FORBIDDEN` | `UNAUTHENTICATED` / `PERMISSION_DENIED` candidates | Authentication and current logical-resource authorization are distinct. A denied replay must not disclose whether retained proof exists or propose a new mutation. |
| `INVALID_ENROLLMENT_TOKEN`, `AUTHORITY_MISMATCH`, `CLUSTER_ID_MISMATCH` | To be selected | Fail closed. A redirect, certificate, endpoint, or token without the required authority validation is not a retry path. |
| `BACKUP_IN_PROGRESS`, `BACKUP_BARRIER_CONFLICT`, `SEAL_MISMATCH`, `PIN_UNAVAILABLE`, `STALE_COORDINATOR`, `INCOMPLETE_MANIFEST`, `OBJECT_VERIFICATION_FAILED` | To be selected | Query the named backup/restore operation and preserve the captured cut. These candidates do not permit an unsafe barrier release. |
| `EPOCH_EXHAUSTED` | To be selected | Administrative stop/fail-closed condition; epochs must never wrap. |
| `INTERNAL` | `INTERNAL` | Report the request/operation identifier. Retry only when the operation has a safe durable identity and caller policy permits it. |

`RETRY_LATER` is reserved for temporary admission, queue, I/O, or policy-evidence conditions. It must not describe a permanent request violation, a retained-proof capacity condition, an authorization denial, a stale/consumed enrollment token, or an unsafe backup/recovery state.

## Proposed retry and replay boundary

1. A mutation uses the caller-generated durable session identifier plus monotonic sequence; callers persist that identity across reconnects and process restarts for the retry-safety interval they require.
2. A timeout, cancellation, or broken stream does not establish whether a mutation applied. The same durable identity and semantic request are required to resolve the outcome; a fresh session must not be treated as the old request.
3. An equal retained identity/fingerprint may release its durable result only after current authorization for the same canonical subject, action, namespace, and full key/span succeeds. Denial conceals record existence, is audited without values or credentials, and never creates a new effect.
4. `RANGE_MISMATCH`/transition candidates require a validated route refresh. A descriptor generation describes the published phase/configuration view; it does not by itself prove final membership.
5. A client compares restore epoch before routing epoch. A prior-restore route fails closed and cannot be repaired by a redirect alone.
6. A caller stops at its deadline, cancellation, or explicit budget. It does not retry a permanent candidate unchanged or weaken consistency without explicit intent.

## Compatibility and observability

All tokens, metadata fields, policy/backup/transition details, and gRPC mappings are proposed and may change before a compatibility review and Gate-B evidence. Future clients tolerate unknown details and use the enclosing gRPC class conservatively. Future servers must not log raw values, credentials, token material, or retained results in error/audit records.

Recovery and upgrade implementations must preserve or reject unsupported session-ledger, resource-profile, configuration/transition, backup-pin, manifest, and restore-epoch records before serving. A downgrade or restore that cannot decode and preserve those records fails closed rather than reinterpreting them.
