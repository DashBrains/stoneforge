# Range lifecycle and splits

Ranges permit ordered keyspace scaling without giving up range-local serial order. A split replaces one serving parent interval with two child intervals at a chosen byte key. It is a correctness protocol, not an administrative metadata edit: the parent must fence writes at one committed point and child replicas must start from a state that exactly reflects that point.

## States and split preconditions

A range is normally `SERVING`. A split is considered only when all of the following hold:

- the parent has a stable leader and quorum;
- the proposed split key `S` satisfies `parent.start < S < parent.end` (with the expected handling for unbounded end) and separates a non-empty logical interval on each side;
- no earlier unfinalized split/reconfiguration conflicts with the operation;
- the target child replica placement is valid for current failure-domain policy;
- sufficient snapshot/log retention exists to bootstrap children without violating recovery limits.

The source range has stable `range_id=P`; the children receive new immutable IDs `L` and `R`. The parent is never repurposed as one child: doing so makes retries, diagnostics, and stale-route fencing ambiguous.

```mermaid
stateDiagram-v2
    [*] --> Serving
    Serving --> SplitPreparing: propose split intent
    SplitPreparing --> SplitFenced: split entry commits
    SplitFenced --> Retiring: child descriptors published
    Retiring --> Tombstoned: drain / retention elapsed
    SplitPreparing --> Serving: abort before fence
    Tombstoned --> [*]
```

## Split protocol

The V1 protocol uses a replicated parent fence, then bootstraps both children from the fenced parent state. This favors a simple, audit-friendly cutover over an invisible online split.

1. **Plan.** The control plane selects `S`, allocates child IDs and target replica sets, and records a non-serving split intent. The directory continues to route all parent keys to `P`.
2. **Prepare replicas.** The parent leader verifies the plan against its current descriptor and may add/catch up required replicas before beginning. No child serves client traffic yet.
3. **Fence in parent Raft.** The parent leader proposes `SplitFence(P, S, L, R, plan_id)` as a normal Raft entry. It is ordered after every pre-existing parent mutation. Once committed, the parent changes its replicated lifecycle state to `SPLIT_FENCED`: it rejects new user mutations (or returns retry) rather than admitting commands that could race the cutover.
4. **Materialize a cut.** Every parent replica applies the fence after all earlier entries. The leader creates a checkpoint/snapshot at `fence_index`, including only `[parent.start, S)` for `L` and `[S, parent.end)` for `R`, plus matching descriptor/configuration metadata. Children must not receive parent-internal keys, deduplication records outside their necessary retained scope, or a different comparator.
5. **Bootstrap child Raft groups.** Each child starts with a genesis configuration matching its intended initial voters and the fenced snapshot as state at its initial index. It elects/establishes a leader and verifies quorum availability. The snapshot partitions retained idempotency ledger records by mutation key, so exactly one child owns and can resolve each retained identity; it also preserves the record's authorization binding for authorize-before-replay. This is a new Raft group, not a continuation of the parent log.
6. **Publish atomically in directory.** A system-range transaction replaces serving descriptor `P` with serving `L` and `R` at a new routing epoch, recording parent lineage and `fence_index`. It is permitted only after durable child readiness evidence is available.
7. **Retire parent.** Parent replicas return `RANGE_MOVED` for all user requests and retain enough split/tombstone metadata to redirect stale clients. After a defined retention period and no administrative hold, they compact/remove parent state.

```mermaid
sequenceDiagram
    participant CP as Control plane
    participant P as Parent Raft P
    participant CL as Child L Raft
    participant CR as Child R Raft
    participant D as System range directory
    participant C as Client

    CP->>P: plan split at S
    P->>P: commit SplitFence at index F
    P->>P: stop admitting user writes
    P->>CL: checkpoint [start,S), state at F
    P->>CR: checkpoint [S,end), state at F
    CL->>CL: establish child quorum
    CR->>CR: establish child quorum
    CP->>D: replace P with L,R at epoch e+1
    C->>P: request with epoch e
    P-->>C: RANGE_MOVED(L/R, e+1)
    C->>CL: retry key < S, same idempotency identity
```

### Reads and scans while the parent is fenced

Before child descriptors are published, the fenced parent may continue serving reads from state applied through the split fence, subject to the normal consistency contract:

- `LINEARIZABLE` reads still require current leader authority, a ReadIndex/quorum-confirmation barrier, and local apply through the returned safe index;
- `SERIALIZABLE` reads use the committed, locally applied leader view and do not bypass the fenced lifecycle check;
- `BOUNDED_STALENESS` and `STALE` reads require a current replica assignment and must satisfy their advertised bounds and response-metadata rules;
- a scan is evaluated entirely against the fenced parent view and never silently crosses or resumes under a child descriptor; and
- once both child descriptors are published, the parent returns `RANGE_MOVED` for every read and write.

These rules preserve read availability during child bootstrap without inventing a directory view in which parent and children simultaneously serve the same key.

### Why the fence is required

Without a single committed parent cut, a mutation could be accepted by the parent after child snapshots were made, producing a lost write, or be applied twice while a retry crosses the split. The fence establishes the last parent index `F`; all commands `<= F` appear exactly once in the appropriate child snapshot, and commands after `F` are routed only after the directory cutover.

A client mutation that times out during the fence/cutover is indeterminate. Its retry uses the same idempotency identity. Within the retained horizon selected by [ADR 0007](../adr/0007-idempotency-retention-and-garbage-collection.md), the child inheriting the key must recognize identities from the parent or use an equivalent split-scoped handoff record. The exact ownership, transfer, garbage-collection, and post-expiry contract remains release-blocking; the design does not claim indefinite exactly-once logical effects.

> **Open decision — split availability:** this protocol intentionally pauses parent writes between fence and directory publication. A later online variant could buffer post-fence writes into replicated child streams, but it must preserve the same fence and retry invariants and requires a separate ADR.

## Descriptor and routing rules during transitions

`PREPARING` descriptors are not client-serving. The directory publishes only the old parent until it can atomically publish both children. There is therefore no committed directory view in which a key is owned by neither range or both ranges.

A proposed sealed backup can interlock with this lifecycle. After its metadata cut is durably `SEALED`, the original parent snapshot, manifest, required log prefix, and checkpoint files remain under `BackupPin` ownership even if this split proceeds before upload completion. Parent retirement, move, repair, drain, replica deletion, and cleanup must not delete or substitute those artifacts; restore uses the original pinned parent cut. This remains Proposed/not implemented and does not authorize early barrier release before Gate-B evidence.

After publication, the following holds:

- `key < S` is owned by `L`; `key >= S` is owned by `R` according to unsigned byte comparison;
- the parent rejects every user operation with a newer descriptor/epoch;
- each child rejects an old descriptor identity and returns its own current route;
- a scan started under `P` never silently crosses into a child. It either completed before the fence or restarts/continues under the published children with documented consistency semantics.

## Other lifecycle operations

Replica additions and removals follow the learner-plus-joint-consensus process in [Raft replication and membership](03-raft-replication-and-membership.md). V1 does not merge ranges. It also does not support changing a range's key bounds except through a split; this avoids turning placement maintenance into a key-ownership protocol.

> **Open decision — automatic splitting:** choose threshold(s) based on size, write rate, or manual control; define how `S` is selected without pathological hot-key or giant-value behavior; and bound concurrent splits so snapshots do not exhaust disk or network capacity.

## Split invariants and required tests

A split implementation must demonstrate these properties with fault injection at every durable transition:

1. **Coverage:** post-publication children cover exactly the parent interval and do not overlap.
2. **Prefix preservation:** every parent command committed through `F` appears once in the correct child state.
3. **No post-fence parent write:** no user command at an index after `F` becomes visible in parent or children.
4. **Retry safety:** retrying any pre-, during-, or post-cutover request preserves its one logical result.
5. **Recovery safety:** crash/restart of every participant before/after each step produces either the pre-split serving parent or a recoverable fenced transition, never two serving owners.
