# Key model and consistency

This document defines the logical data contract for V1. Transport message shapes and error codes are intentionally left to the [API documentation](../api/); an ADR should be added before changing comparison, consistency, or acknowledgement semantics.

## Byte keys, ordering, and ranges

Namespaces, keys, and values are opaque finite byte strings. A logical key is the tuple `(namespace, key)`; namespaces isolate keyspaces and are encoded by an internal collision-proof codec rather than by reserving a user-visible key prefix. V1 defines the namespace in routing and storage semantics. Gate-A selects namespace/action/span authorization boundaries, while credential integration, numerical quotas, and tenant-administration products remain non-final. The system does not interpret these byte strings as UTF-8, numbers, or paths. Ordering within a namespace is **unsigned lexicographic byte ordering**:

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

> **Proposed release blocker — resource limits:** [ADR 0016](../adr/0016-resource-limits-and-admission-contract.md) selects a committed versioned resource-limit profile and enforceable parser/allocation, ingress, canonical-entry, peer/snapshot, and response layers for encoded key/value, mutation/batch, scan/page, Raft-entry, and internal-envelope bounds. No numerical cap, final wire/error shape, or Gate-B-accepted profile exists yet; client commands must be bounded before proposal.

## Operations and atomicity

A mutation is an encoded command proposed to exactly one range leader. V1 supports:

- `Get(key)`;
- `Put(key, value)`;
- `Delete(key)`;
- `CompareAndSet(key, expected, replacement)` where `expected` can explicitly mean absent;
- an optional bounded, single-range `WriteBatch` whose effects are all-or-nothing; and
- `Scan(start, end, limit, direction)` constrained to one descriptor.

A batch is rejected before proposal if any key lies outside the addressed range. Its operations execute deterministically in request order and commit atomically. If any compare-and-set predicate fails, the entire batch returns `CONDITION_FAILED` and applies no mutation. There is no silent decomposition of a client operation across ranges. A scan that reaches a boundary returns a continuation/descriptor boundary, not an implicitly inconsistent multi-range result.

Idempotency is part of the proposed external contract: every mutation carries a caller-generated client session ID and monotonically increasing request sequence. The client must persist and reuse its session ID across process and connection restarts for as long as it requires retry safety; a connection-scoped replacement ID cannot resolve an indeterminate earlier mutation. A replicated, range-local session/sequence ledger stores the canonical semantic fingerprint, deterministic result, applied index, per-scope high-water mark, and retained floor/tombstones. An equal retained identity/fingerprint returns its durable original result; a differing fingerprint returns `IDEMPOTENCY_CONFLICT`; an identity at or below a retired floor returns the explicit proposed `IDEMPOTENCY_EXPIRED` outcome and is never admitted as new work. Ledger GC is a replicated, crash-atomic transition, and proof-endangering ledger pressure stops new idempotent mutation admission with the distinct proposed `IDEMPOTENCY_RETENTION_PRESSURE` condition rather than deleting proof early. Ledger records and tombstones are included in snapshots and recovery; a split transfers each retained record only to the child owning its mutation key. The retained horizon and numerical policy remain unselected under [ADR 0007](../adr/0007-idempotency-retention-and-garbage-collection.md); this Proposed/not-implemented contract does not claim indefinite replay safety.

## Consistency modes

Every read request names one mode. The protobuf `UNSPECIFIED` sentinel is rejected with `INVALID_ARGUMENT`; there is no unlabelled server default. SDKs may default to `LINEARIZABLE` only when they expose that choice in their public contract.

| Mode | Where served | Guarantee | Typical mechanism |
| --- | --- | --- | --- |
| `LINEARIZABLE` | Current leader only | Observes a state at least as recent as all operations completed before the read began; ordered with committed writes. | Lease-free ReadIndex/quorum confirmation, then wait until local apply index reaches the returned index. |
| `SERIALIZABLE` | Current leader only | Read is served from committed leader state but is not promised real-time ordering relative to other operations. | Apply committed entries before serving; no read-index round trip. |
| `BOUNDED_STALENESS(max_age, max_lag)` | A current replica | Proposed only: local replication-evidence age and optional index lag, not wall-clock age of a value. | Replica admits only with valid authenticated leader/commit evidence for its current assignment and term; otherwise rejects without weakening to `STALE`. |
| `STALE` | A current replica | A self-consistent local applied snapshot; no freshness or real-time guarantee. | Read at the replica's current applied state. It may return replication-evidence metadata only when qualifying evidence exists, clearly identified as evidence age rather than value age. |

The proposed bounded-read model uses a local monotonic replication-evidence record captured when a current assigned replica receives authenticated leader/commit evidence for its current descriptor and term. It admits only when `evidence_age = now - receipt_monotonic` satisfies the required nonzero age bound and optional `index_lag = max(0, evidence_commit_index - local_applied_index)` satisfies any requested nonzero lag bound. Evidence is invalidated on assignment, term, leader, restart, or applicable snapshot-install change; restart begins with no evidence. The reported age is evidence age, not wall-clock value age, and `STALE` has no freshness guarantee. Field presence/names and the proposed `STALE_READ_UNAVAILABLE` outcome remain non-final under [ADR 0014](../adr/0014-bounded-staleness-time-model.md).

A `LINEARIZABLE` read must not be implemented as “read from whoever believes it is leader.” It requires the leader to establish that it still holds authority in its term and then apply through the safe index. The recommended V1 mechanism is Raft ReadIndex; leader leases are deferred because clock and lease-transfer assumptions would need their own ADR. The Raft dissertation is the primary reference for this distinction: [linearizable read-only queries](https://web.stanford.edu/~ouster/cgi-bin/papers/OngaroPhD.pdf).

All successful writes are linearizable unless V1 later introduces an explicitly named weaker write mode. Completion means the command is committed and has passed the leader's atomic state-machine apply boundary. A failed or timed-out request is **indeterminate**: the client must retry with the same idempotency identity, not infer non-application.

## Preconditions and response metadata

Requests include namespace, range ID, per-range `descriptor_generation`, and global `routing_epoch`. A server rejects a mismatched generation; it may accept a safely older global epoch only when the matching generation proves that the request still targets the same serving range. Otherwise it returns a structured stale-route response containing newer descriptor(s). See [routing generations and epochs](02-routing-and-control-plane.md).

Responses include at least:

- `range_id`, descriptor generation, and routing epoch used;
- for reads, the serving replica, `applied_index`, known commit index, and optional qualifying replication-evidence kind, local evidence age, and linked evidence commit index;
- for mutations, the committed/applied Raft index and idempotency outcome.

These fields make retry, observability, and stale-read behavior explicit rather than inferred from topology.

## Logical invariants

- **Order invariant:** all components use precisely the byte ordering above.
- **Range-locality invariant:** a committed user command references only keys in its range's then-current bounds.
- **Read visibility invariant:** a result contains no effect from an entry with index greater than the replica's applied index.
- **Conditional invariant:** a conditional write evaluates its predicate in deterministic apply order, never against an optimistic local pre-read.
- **Retry invariant:** the request boundary authenticates, validates the canonical subject/resource/fingerprint, and applies current authorization before releasing a retained result. A current denial returns `FORBIDDEN`, conceals record existence, is audited, and never proposes new work. For an authorized same identity/fingerprint, replay does not create a second logical mutation; after proof retirement, the server returns proposed `IDEMPOTENCY_EXPIRED` rather than silently treating the request as new.

The atomic storage boundary that enforces the latter two is specified in [storage and recovery](05-storage-and-recovery.md).
