# ADR 0016: Resource limits and admission contract

- **Status:** Proposed
- **Date:** 2026-08-31
- **Release impact:** Distributed writes and stable client/internal message contracts remain blocked until enforceable resource limits and rejection semantics are accepted and verified.

## Context

Keys, values, batches, scans, Raft entries, and internal transport envelopes consume resources at several layers. A client payload can be amplified by protobuf framing, validation copies, Raft replication, WAL/log persistence, RocksDB write batches, idempotency records, snapshots, retries, and response buffering. Unbounded commands can monopolize memory, storage, apply time, or transport queues and defeat otherwise correct fairness and repair guardrails.

The design requires commands to be bounded before they enter Raft and already requires bounded peer envelopes and append batches. It does not yet define numerical limits, whether limits are durable cluster-format constraints or adjustable policy, or the stable rejection and compatibility contract. [ADR 0007](0007-idempotency-retention-and-garbage-collection.md) separately owns retention, GC, and safety when accumulated idempotency proof approaches capacity; the two decisions must classify that condition consistently with per-command limits and temporary admission pressure.

## Gate-A selected contract requirements

The selected Proposed contract defines:

1. maximum encoded namespace and key sizes, including internal encoding overhead;
2. maximum value and individual mutation-command sizes;
3. maximum batch operation count and total encoded bytes, including predicate and idempotency metadata;
4. scan start/end request size, requested item limit, page/response byte limits, continuation behavior, and server-side truncation rules;
5. maximum Raft command/entry, append batch, peer envelope, snapshot chunk, and control-message sizes;
6. the exact admission layer for each check, with client commands rejected before proposal and oversized peer traffic rejected before unbounded allocation;
7. the permanent-limit error and retry contract tracked by the [API error model](../api/error-model.md): whether size/count violations remain `INVALID_KEY` with gRPC `INVALID_ARGUMENT` or use an additive stable reason, whether callers must alter the request, and whether any operation can be split without weakening its requested atomicity or semantics;
8. worst-case memory, network, WAL/log, state-machine, idempotency, and snapshot amplification accounting, including per-command idempotency key/fingerprint/result metadata;
9. whether each limit is a fixed compatibility/format constraint, a cluster-wide committed setting, or a local policy that cannot alter correctness;
10. upgrade, downgrade, mixed-version, restore, and rolling-configuration behavior when limits change;
11. observability, quota interaction, queue accounting, and pressure tests for requests near every boundary; and
12. one consistent classification of temporary retryable admission pressure, permanent request size/count violations, and accumulated retained-idempotency-proof pressure owned by ADR 0007.

**Gate-A selected direction:** use a versioned `ResourceLimitProfile` committed through the metadata quorum, with exact external/internal encoded byte and count limits, measurement version, and feature/protocol floor selected only from reproducible reference-deployment amplification evidence. Enforce parser/allocation ceilings before allocation, request and aggregate limits before proposal, canonical Raft-entry checks before append, and bounded peer/snapshot/response construction. Nodes may apply stricter temporary local admission but never relax the committed correctness limit; mixed versions use the lowest compatible effective limit. Permanent limit violation has the proposed `RESOURCE_LIMIT_EXCEEDED`/`INVALID_ARGUMENT` non-retry contract, while `RETRY_LATER` remains temporary-only and retained-proof pressure remains ADR 0007's distinct condition. Numerical caps, final wire/error shape, and all verification remain planned/non-final; this selection does not change the Proposed status or release impact.

## Required invariants

- No client-controlled request can cause an unbounded Raft entry, memory allocation, scan response, snapshot chunk, or peer-transport envelope.
- A mutation or batch is fully validated against applicable limits before any part enters the replicated log; rejection never produces a partial effect.
- A batch or scan cannot evade a total-byte limit by using many individually valid fields or entries.
- Mixed-version nodes enforce a compatible effective limit that cannot commit data an eligible voter or recovery path cannot decode, persist, apply, snapshot, or replay.
- Limit changes never reinterpret existing keys/values or make committed state unrecoverable.
- Rejections are explicit and observable and never silently weaken consistency, atomicity, or durability.
- `RETRY_LATER` is reserved for genuinely temporary pressure. A permanent size/count violation follows the Gate-A-selected Proposed non-retry contract, and proof-endangering retained-idempotency pressure follows ADR 0007 rather than being collapsed into either category.
- Guidance to split work is exposed only when the split preserves the original operation's atomicity and semantics; otherwise the caller must change the request.

## Required verification

P0 tests must exercise exactly-at, one-below, and one-above boundaries for every external and internal limit; encoded-versus-logical size differences; large operation counts; compression and framing expansion; retries; leader change; snapshot creation/install; split handoff; mixed versions; lowered limits; and sustained near-limit load alongside cold-range heartbeats and reads. They must distinguish temporary admission pressure from permanent request violations and from retained-idempotency-proof capacity pressure, reject unchanged permanent violations without retryable-overload semantics, and verify any documented splitting guidance only for operations whose atomicity and meaning are preserved. Performance tests must report amplification and tail latency, not only accepted request throughput.

## Consequences while proposed

- API and protobuf shapes remain non-final with respect to size limits and rejection details.
- Implementations may use conservative prototype caps, but those values cannot be advertised as stable contracts.
- Distributed writes and stable client/internal message contracts remain blocked until a concrete limit set and admission mechanism satisfying these invariants is accepted and verified; accepting this requirements record alone is not sufficient.
