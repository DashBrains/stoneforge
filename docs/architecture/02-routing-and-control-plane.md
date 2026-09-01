# Routing and control plane

The control plane tells clients and nodes *which range is entitled to serve a key*. It does not bypass the data-plane consensus path. Its durable source of truth is the **system range**, a reserved, bootstrapped Raft range whose own descriptor is supplied by static bootstrap configuration and then maintained through normal Raft replication.

## Directory records

The directory is ordered by range start key and contains one committed descriptor per serving range:

```text
RangeDescriptor {
  range_id: uint64
  namespace: bytes
  start_key: bytes                 // inclusive within namespace
  end_key: bytes | unbounded       // exclusive
  descriptor_generation: uint64
  routing_epoch: uint64
  replicas: [{ node_id, replica_id, role }]
  raft_configuration_id: bytes
  state: SERVING | PREPARING | RETIRING
  parent_range_id: uint64?         // for split lineage
}
```

`range_id` identifies a logical Raft group. A descriptor generation changes whenever the descriptor changes. `routing_epoch` is a monotonic fence for the directory view; it advances on any change that can alter a client's route or authority. Exact encoding, record keys, and bootstrap configuration belong in [ADRs](../adr/).

The directory must satisfy these committed invariants:

- serving descriptors form a complete, non-overlapping partition of each namespace's user keyspace;
- each serving descriptor has one valid Raft configuration and no duplicate `(node_id, replica_id)`;
- every advertised voter is either a current voter or is introduced by a published, fenced transition;
- a descriptor is never published as `SERVING` before the named data-plane range has committed the corresponding lifecycle transition.

## Lookup and request routing

A client starts with one or more bootstrap addresses for the system range. It reads/caches a descriptor for `key`, then sends the operation to an advertised replica, which forwards to the leader or returns its leader hint. Caches are an optimization only; correctness comes from the request fence and authoritative response.

```mermaid
sequenceDiagram
    participant C as Client
    participant D as System range directory
    participant O as Old range leader
    participant N as New range leader

    C->>D: lookup(key) at directory epoch e
    D-->>C: descriptor R, routing epoch e
    C->>O: Put(key), range=R, epoch=e
    Note over O,N: split or placement transition commits
    O-->>C: STALE_ROUTE(new descriptors, epoch e+1)
    C->>D: refresh descriptor
    D-->>C: descriptor child R2, epoch e+1
    C->>N: retry same idempotency identity, R2, epoch e+1
    N-->>C: committed result
```

A request includes range identity, descriptor generation, and routing epoch. The receiving replica validates all of the following before serving or forwarding:

1. its local descriptor covers the key and recognizes the requested range identity;
2. it is a valid replica in the descriptor/configuration needed for that mode;
3. the request epoch is not too old for an authority-changing transition; and
4. for a mutation, the key lies within the leader's replicated bounds at proposal time.

On failure it returns `STALE_ROUTE`, `RANGE_MOVED`, `NOT_LEADER`, or `RANGE_UNAVAILABLE` with sufficient current descriptor/leader information when safe to disclose. Redirects are hints, never proof of authority.

### Generation and epoch acceptance rule

`descriptor_generation` fences changes to one range descriptor. `routing_epoch` identifies the globally ordered directory revision that produced a routing view. A replica rejects any request whose range identity or generation does not match its committed descriptor. It may accept an older global routing epoch only when the matching generation proves that ownership, bounds, membership, and serving state for that range have not changed.

Once a split boundary or ownership transition is committed, successor descriptors advance their generations and the global routing epoch. The parent refuses requests whose key belongs to a child under the new view. This prevents an old client from writing the parent after the child has become authoritative.

The proposed transition contract uses both a globally monotonic routing epoch and a per-descriptor generation. In one system-range transaction, the directory conditionally allocates `next_routing_epoch`, assigns it to every descriptor in the atomic change set, records the transaction ID and descriptor digests, and persists the successor counter. The durable epoch identity is `(restore_epoch, routing_epoch)`; epoch zero is never published, retries reuse their transaction ID rather than guessing an epoch, and exhaustion fails closed rather than wrapping. A matching generation proves only the descriptor's published phase, not that a joint configuration is final. This remains Proposed/not implemented under [ADR 0009](../adr/0009-routing-epoch-allocation.md).

## Control-plane responsibilities

The control plane maintains intent and admission; the data plane realizes it.

| Control-plane action | Data-plane completion criterion |
| --- | --- |
| Add/replace replica | Learner is caught up, then membership transition commits through joint consensus. |
| Remove replica | Joint configuration commits, then final configuration excluding it commits. |
| Split range | Parent commits split fence and child bootstrap state; only then are child descriptors published. |
| Decommission node | All replicas have been moved or removed through their owning ranges. |
| Mark node unavailable | May influence placement; it does not change a range quorum or elect a leader. |

The Gate-A-selected Proposed publication relationship in [ADR 0012](../adr/0012-reconfiguration-publication-and-fencing.md) maps learner, committed `ConfigJoint`, committed `ConfigFinal`, and cleanup phases to explicit descriptor roles, `raft_configuration_id`, generation/epoch advances, and client fences. Metadata intent remains orchestration only and never substitutes for the range's committed Raft configuration. This mapping remains release-blocking, unimplemented, and non-stable until Gate B.

A scheduler may use heartbeats, capacity, and failure-domain labels, but liveness observations are advisory. Only committed membership determines a Raft quorum. Node IDs must be stable, unique, and tied to authenticated transport identities.

> **Proposed/not-implemented bootstrap contract:** first formation is operator-rooted: an operator distributes a cluster CA, cluster ID, and one-time genesis token out of band to the initial voters. A quorum-worth of matching genesis proofs may form and consume that token exactly once. Once formed, the metadata quorum is the authority for single-use enrollment tokens: it validates, consumes, revokes, and audits them in current linearizable metadata before learner assignment; tokens never alter quorum membership directly. Clients validate the configured CA chain, cluster ID, and restore epoch on every response and redirect. Directory-instance and node-key bindings reject copied identities. This design remains Proposed and blocked on Gate-B evidence under [ADR 0015](../adr/0015-bootstrap-discovery-and-authentication.md).

## Failure behavior

- If the directory is unavailable but a client has a cached descriptor, it may continue range operations until a range rejects the epoch; it cannot safely discover a newly split/moved range.
- If a target range lacks quorum, strong operations fail unavailable rather than falling back to a local RocksDB write.
- If a client races a split, retry is required. Within the retained horizon defined by [ADR 0007](../adr/0007-idempotency-retention-and-garbage-collection.md), the stable identity and split handoff prevent duplicate effects; after retained proof expires, the Gate-A-selected Proposed contract returns an explicit expiry outcome without reproposal.
- A stale replica never becomes authoritative merely because its RocksDB data looks complete. It must rejoin via Raft and the current descriptor/configuration.

Raft authority is described in [replication and membership](03-raft-replication-and-membership.md); split fencing is specified in [range lifecycle](04-range-lifecycle-and-splits.md).
