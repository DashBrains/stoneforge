# API error model

The protobuf files in this directory are non-final design contracts. This document defines the intended application-level meaning of failed gRPC calls; it does not yet freeze generated bindings or protobuf detail types.

## Envelope

Every failed RPC returns a non-OK gRPC status. Implementations should attach a structured error detail using `google.rpc.Status` and `google.rpc.ErrorInfo` when the common protobuf types are available. Until a Stoneforge-specific detail message is added to the wire contract, clients must rely on the gRPC status and the stable `reason` token below, not on human-readable `message` text.

For errors that can safely help a client recover, metadata may include:

- `range_id`, `descriptor_generation`, and `routing_epoch` — the routing view that was rejected;
- `current_descriptor` — a serialized current range descriptor, when disclosure is safe;
- `leader_address` and `leader_replica_id` — a routing hint, not a guarantee;
- `retry_after_ms` — an advisory lower bound; and
- `applied_index` — the local applied state relevant to a stale-read response.

Metadata is advisory. Clients must validate the descriptor/range relationship before retrying and must retain their own timeout and retry budgets.

## Stable reasons and gRPC mapping

| Reason | gRPC status | Meaning | Client action |
| --- | --- | --- | --- |
| `RANGE_MISMATCH` | `FAILED_PRECONDITION` | The supplied range ID or descriptor generation is stale, the routing epoch cannot be accepted safely, or the namespace/key is outside the addressed range. | Refresh routing from the supplied/current descriptor and retry if the operation is retry-safe. |
| `NOT_LEADER` | `FAILED_PRECONDITION` | The replica cannot serve a leader-required operation. | Re-resolve or follow a validated leader hint; retry within budget. |
| `RETRY_LATER` | `UNAVAILABLE` | The range is initializing, applying, overloaded, or temporarily lacks a safe serving path. | Back off; honor `retry_after_ms` when present. |
| `STALE_READ_UNAVAILABLE` | `UNAVAILABLE` | No local replica can meet the requested stale-read constraints. | Retry elsewhere or relax consistency only if the application explicitly permits it. |
| `CROSS_RANGE_UNSUPPORTED` | `FAILED_PRECONDITION` | A range-local batch/transaction names more than one range. | Repartition the work or use a future cross-range protocol; do not retry unchanged. |
| `CONDITION_FAILED` | `ABORTED` | A predicate inside an atomic batch did not match, so no operation in the batch was applied. A standalone compare-and-set instead returns `applied=false` in an OK response. | Read/recompute and retry only if application semantics allow it. |
| `IDEMPOTENCY_CONFLICT` | `ALREADY_EXISTS` | An idempotency key was reused with a different request fingerprint. | Treat as a client bug; generate a new key only for a new logical operation. |
| `INVALID_KEY` | `INVALID_ARGUMENT` | A key, span, limit, or request shape violates API constraints. | Correct the request; do not retry unchanged. |
| `UNAUTHORIZED` | `UNAUTHENTICATED` | Authentication is absent, invalid, or expired. | Refresh credentials; retry only after doing so. |
| `FORBIDDEN` | `PERMISSION_DENIED` | The caller is authenticated but not authorized. | Do not retry without a permission change. |
| `CLUSTER_UNAVAILABLE` | `UNAVAILABLE` | No eligible replica can be reached or quorum cannot currently serve the request. | Exponential backoff with jitter until the caller deadline. |
| `INTERNAL` | `INTERNAL` | An unexpected server failure occurred. | Retry only for idempotent/safely deduplicated operations and report the request ID. |

Admission-control rejection uses `RETRY_LATER` and includes advisory `retry_after_ms` when available; no separate reason token is required without a concrete client need.

`DEADLINE_EXCEEDED` and `CANCELLED` retain their normal gRPC meanings. A client timeout does not establish whether a mutation committed. Retrying an uncertain mutation requires the same idempotency key and must remain within the server's retained idempotency horizon.

## Retry rules

1. Do not retry `INVALID_ARGUMENT`, `PERMISSION_DENIED`, or `IDEMPOTENCY_CONFLICT` unchanged.
2. For `RANGE_MISMATCH`, refresh the descriptor before retrying; repeated mismatches consume the retry budget.
3. Retry writes only when an idempotency key is supplied and remains stable for the logical operation.
4. Stop retries at the caller deadline, cancellation, or explicit application retry budget.
5. Do not silently issue a weaker read after a strong read fails. A different consistency mode requires explicit client intent.

## Compatibility rules

- Reason tokens are uppercase ASCII identifiers and are additive. Clients must tolerate unknown reasons by using the enclosing gRPC status class.
- Human-readable status messages are diagnostic and unstable.
- Metadata keys are additive; unknown keys must be ignored.
- A future Stoneforge protobuf error-detail message must preserve these reason meanings and may add typed replacements for advisory metadata.
