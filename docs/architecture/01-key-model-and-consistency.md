# Key model and consistency

This document defines the logical data contract for V1. Transport message shapes and error codes are intentionally left to the [API documentation](../api/); an ADR should be added before changing comparison, consistency, or acknowledgement semantics.

## Byte keys, ordering, and ranges

Namespaces, keys, and values are opaque finite byte strings. A logical key is the tuple `(namespace, key)`; namespaces isolate keyspaces and are encoded by an internal collision-proof codec rather than by reserving a user-visible key prefix. V1 defines the namespace in routing and storage semantics while authentication, quotas, and tenant administration remain open. The system does not interpret these byte strings as UTF-8, numbers, or paths. Ordering within a namespace is **unsigned lexicographic byte ordering**:

1. compare the first byte at which two keys differ, treating each byte as `0..255`;
2. the lower byte sorts first;
3. if one key is a prefix of the other, the shorter key sorts first.

This is the comparison used by scan order within a namespace. Directory lookup and physical range boundaries compare the canonical internal encoding of `(namespace, key)`, which must preserve namespace isolation and key order. It must match the effective RocksDB comparator. V1 uses the built-in bytewise comparator; installing a custom RocksDB comparator is prohibited because it would invalidate replicated ordering semantics.

A range descriptor owns `[start_key, end_key)`. `start_key` is inclusive. `end_key` is exclusive; an unbounded end is represented structurally, **not** by reserving a user byte sequence. Adjacent ranges meet where the left end equals the right start.

| Example | Result |
| --- | --- |
| `0x61` (`a`) vs `0x6100` | `0x61 < 0x6100` |
| `0x7f` vs `0x80` | `0x7f < 0x80` |
| `0xff` vs `0xff00` | `0xff < 0xff00` |
| Range `[0x61, 0x7a)` | includes `a`, excludes `z` |

The empty key is valid within a namespace. Empty values are valid and distinct from an absent key. Deletion creates logical absence; retaining tombstones is an implementation detail that must not alter scans or conditional operations.

> **Open decision — key/value limits:** V1 needs a maximum key size, value size, batch size, and scan response size. These limits must be enforced before a command enters the Raft log, and must account for log/snapshot amplification.

## Operations and atomicity

A mutation is an encoded command proposed to exactly one range leader. V1 supports:

- `Get(key)`;
- `Put(key, value)`;
- `Delete(key)`;
- `CompareAndSet(key, expected, replacement)` where `expected` can explicitly mean absent;
- an optional bounded, single-range `WriteBatch` whose effects are all-or-nothing; and
- `Scan(start, end, limit, direction)` constrained to one descriptor.

A batch is rejected before proposal if any key lies outside the addressed range. Its operations execute deterministically in request order and commit atomically. If any compare-and-set predicate fails, the entire batch returns `CONDITION_FAILED` and applies no mutation. There is no silent decomposition of a client operation across ranges. A scan that reaches a boundary returns a continuation/descriptor boundary, not an implicitly inconsistent multi-range result.

Idempotency is part of the external contract: every mutation carries a client/session ID and monotonically increasing request sequence (or equivalent opaque idempotency token). Within the retained idempotency horizon, replicated state records enough deduplication information to return the original result after retry without reapplying the mutation. The horizon, post-expiry outcome, replicated garbage-collection protocol, pressure behavior, snapshot representation, and split handoff are unresolved release-blocking decisions tracked by [ADR 0007](../adr/0007-idempotency-retention-and-garbage-collection.md). No implementation may claim indefinite replay safety.

## Consistency modes

Every read request names one mode. The protobuf `UNSPECIFIED` sentinel is rejected with `INVALID_ARGUMENT`; there is no unlabelled server default. SDKs may default to `LINEARIZABLE` only when they expose that choice in their public contract.

| Mode | Where served | Guarantee | Typical mechanism |
| --- | --- | --- | --- |
| `LINEARIZABLE` | Current leader only | Observes a state at least as recent as all operations completed before the read began; ordered with committed writes. | Lease-free ReadIndex/quorum confirmation, then wait until local apply index reaches the returned index. |
| `SERIALIZABLE` | Current leader only | Read is served from committed leader state but is not promised real-time ordering relative to other operations. | Apply committed entries before serving; no read-index round trip. |
| `BOUNDED_STALENESS(max_age, max_lag)` | A current replica | May lag the leader, but only within advertised age and applied-index/commit-index limits. | Replica proves fresh heartbeat/commit metadata and applied index; otherwise rejects. |
| `STALE` | A current replica | A self-consistent local applied snapshot; no freshness or real-time guarantee. | Read at the replica's current applied state, returning observed applied index, descriptor generation, routing epoch, and observed age. |

A `LINEARIZABLE` read must not be implemented as “read from whoever believes it is leader.” It requires the leader to establish that it still holds authority in its term and then apply through the safe index. The recommended V1 mechanism is Raft ReadIndex; leader leases are deferred because clock and lease-transfer assumptions would need their own ADR. The Raft dissertation is the primary reference for this distinction: [linearizable read-only queries](https://web.stanford.edu/~ouster/cgi-bin/papers/OngaroPhD.pdf).

All successful writes are linearizable unless V1 later introduces an explicitly named weaker write mode. Completion means the command is committed and has passed the leader's atomic state-machine apply boundary. A failed or timed-out request is **indeterminate**: the client must retry with the same idempotency identity, not infer non-application.

## Preconditions and response metadata

Requests include namespace, range ID, per-range `descriptor_generation`, and global `routing_epoch`. A server rejects a mismatched generation; it may accept a safely older global epoch only when the matching generation proves that the request still targets the same serving range. Otherwise it returns a structured stale-route response containing newer descriptor(s). See [routing generations and epochs](02-routing-and-control-plane.md).

Responses include at least:

- `range_id`, descriptor generation, and routing epoch used;
- for reads, the serving replica, `applied_index`, known commit index, and an observed-age measurement for non-strong modes;
- for mutations, the committed/applied Raft index and idempotency outcome.

These fields make retry, observability, and stale-read behavior explicit rather than inferred from topology.

## Logical invariants

- **Order invariant:** all components use precisely the byte ordering above.
- **Range-locality invariant:** a committed user command references only keys in its range's then-current bounds.
- **Read visibility invariant:** a result contains no effect from an entry with index greater than the replica's applied index.
- **Conditional invariant:** a conditional write evaluates its predicate in deterministic apply order, never against an optimistic local pre-read.
- **Retry invariant:** while the identity remains within the accepted retained idempotency horizon, re-executing it does not create a second logical mutation; after expiry, the server must return the stable outcome selected by ADR 0007 rather than silently treating the request as new.

The atomic storage boundary that enforces the latter two is specified in [storage and recovery](05-storage-and-recovery.md).
