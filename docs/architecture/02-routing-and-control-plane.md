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

The initial design therefore uses both a globally monotonic routing epoch and a per-descriptor generation. A future ADR may remove the global epoch if measurement proves that its serialization cost outweighs the simpler multi-descriptor consistency model.

## Control-plane responsibilities

The control plane maintains intent and admission; the data plane realizes it.

| Control-plane action | Data-plane completion criterion |
| --- | --- |
| Add/replace replica | Learner is caught up, then membership transition commits through joint consensus. |
| Remove replica | Joint configuration commits, then final configuration excluding it commits. |
| Split range | Parent commits split fence and child bootstrap state; only then are child descriptors published. |
| Decommission node | All replicas have been moved or removed through their owning ranges. |
| Mark node unavailable | May influence placement; it does not change a range quorum or elect a leader. |

A scheduler may use heartbeats, capacity, and failure-domain labels, but liveness observations are advisory. Only committed membership determines a Raft quorum. Node IDs must be stable, unique, and tied to authenticated transport identities.

> **Open decision — discovery and authentication:** V1 needs a signed/bootstrap-pinned system-range endpoint list and mutual node authentication. Without that, a client cannot safely distinguish a helpful redirect from a topology spoof.

## Failure behavior

- If the directory is unavailable but a client has a cached descriptor, it may continue range operations until a range rejects the epoch; it cannot safely discover a newly split/moved range.
- If a target range lacks quorum, strong operations fail unavailable rather than falling back to a local RocksDB write.
- If a client races a split, retry is required. Within the retained horizon defined by [ADR 0007](../adr/0007-idempotency-retention-and-garbage-collection.md), the stable identity and split handoff prevent duplicate effects; post-expiry behavior remains unresolved.
- A stale replica never becomes authoritative merely because its RocksDB data looks complete. It must rejoin via Raft and the current descriptor/configuration.

Raft authority is described in [replication and membership](03-raft-replication-and-membership.md); split fencing is specified in [range lifecycle](04-range-lifecycle-and-splits.md).
