# Raft replication and membership

Each range is an independent Raft state machine. A Raft log entry is the sole ordered input to a range's user KV state, descriptor-local lifecycle state, and replicated deduplication table. This section adopts Raft's terminology and safety properties from the primary source: [Ongaro and Ousterhout, 2014](https://raft.github.io/raft.pdf). Implementation-specific message schemas belong in the [API documentation](../api/).

## Replica lifecycle

```mermaid
stateDiagram-v2
    [*] --> Bootstrap
    Bootstrap --> Learner: descriptor assigns replica
    Learner --> Voter: caught up; joint config commits
    Voter --> Leader: election wins current quorum
    Leader --> Voter: higher term / step down
    Voter --> Draining: removal begins
    Draining --> Removed: final config excludes replica
    Removed --> [*]
    Learner --> Removed: cancel before promotion
    Voter --> Recovering: crash or snapshot install
    Recovering --> Learner: rejoin requires catch-up
    Recovering --> Voter: remains in committed config and catches up
```

A learner receives the log and snapshots but is not counted for elections or commitment. It is the required starting point for a new replica so that adding capacity cannot immediately reduce availability. A voter is counted under the current Raft configuration. A removed replica stops serving and destroys/archives state only after the final configuration excludes it and operational retention requirements permit it.

Every replica persists, before responding as required by Raft:

- `currentTerm` and `votedFor`;
- a durable Raft log (or snapshot plus suffix), including entry term/index;
- the committed/applied progress required to reconstruct state safely; and
- the latest installed snapshot metadata and configuration.

Election timeouts, heartbeat cadence, batching, flow control, and maximum uncommitted bytes are tunables, but they must not weaken Raft's persistent-state and voting rules.

## Leader lifecycle and client commands

Only the leader for the current term proposes a user command. It appends the encoded command at the next index, replicates it, and advances `commitIndex` only according to the active configuration. Followers apply only committed entries in index order. A leader must first commit an entry in its own term before relying on prior-term entries for normal commitment rules.

```mermaid
sequenceDiagram
    participant C as Client
    participant L as Leader
    participant F1 as Follower 1
    participant F2 as Follower 2

    C->>L: Put + idempotency identity
    L->>L: append entry i locally (durable)
    par replicate
        L->>F1: AppendEntries(i)
        F1->>F1: durable append
        F1-->>L: ack(i)
    and
        L->>F2: AppendEntries(i)
        F2->>F2: durable append
        F2-->>L: ack(i)
    end
    L->>L: commit i under active config
    L->>L: atomically apply i to RocksDB state
    L-->>C: success, committed index i
    L->>F1: commitIndex >= i
    L->>F2: commitIndex >= i
```

The exact ordering of local log fsync, follower acknowledgements, and response must be specified in the storage implementation, but it may not acknowledge a Raft append whose persistence will be forgotten after a power loss. See [storage and recovery](05-storage-and-recovery.md).

For a `LINEARIZABLE` read, a newly elected leader is not read-ready until it has committed an entry in its current term—normally a no-op—or the selected Raft library demonstrates an equivalent safe-read proof. After that precondition, the leader performs ReadIndex/quorum confirmation in its current term, obtains a safe committed index, waits until its state machine has applied through that index, then reads. Before it is read-ready, it defers the request or returns `RETRY_LATER`; it never serves a local RocksDB read or silently weakens consistency merely because it was recently leader. The fuller safety discussion is in Ongaro's [dissertation](https://web.stanford.edu/~ouster/cgi-bin/papers/OngaroPhD.pdf).

## Membership changes: learner then joint consensus

Changing voters changes the quorum rule and is safety-sensitive. V1 follows Raft joint consensus, never an atomic overwrite of the voter list:

1. The control plane chooses a target set and adds new physical replicas as non-voting learners.
2. Each learner installs a snapshot/log and catches up to a configured threshold.
3. The current leader proposes a `ConfigJoint(old_voters, new_voters)` entry.
4. After it commits, entries require a majority of **both** old and new voter sets; elections obey the same joint rule.
5. The leader proposes `ConfigFinal(new_voters)`.
6. Only after final commit may removed voters stop participating; newly admitted voters become ordinary voters.

```mermaid
flowchart LR
    A[Old voters: A B C] --> B[Add D as learner]
    B --> C[D catches up]
    C --> D[Commit joint config: ABC + BCD]
    D --> E[Quorum requires majority of both sets]
    E --> F[Commit final config: B C D]
    F --> G[A is removed]
```

For example, replacing `A` with `D` transitions from `{A,B,C}` to joint `{A,B,C} ∪ {B,C,D}`, then to `{B,C,D}`. The joint phase prevents a quorum of an old configuration and a disjoint quorum of a new configuration from both making progress. The range Raft log is authoritative for these committed configurations. The proposed publication workflow records a durable `ReconfigurationIntent` but reconciles it to committed range truth after retries, crashes, or leader changes. A catching-up learner may be published as `LEARNER, serving=false`; a committed `ConfigJoint` descriptor identifies that exact joint `raft_configuration_id`, marks a final-removal candidate `DRAINING, serving=false`, and allocates a new generation/epoch; a committed `ConfigFinal` descriptor identifies the final configuration and fences/removes former voters from selection. At most one unfinalized voter transition exists per range. These phase mappings remain Proposed/not implemented under [ADR 0012](../adr/0012-reconfiguration-publication-and-fencing.md); metadata intent alone cannot alter the active quorum.

Important prohibitions:

- Do not pipeline unrelated configuration changes. At most one unfinalized configuration change exists per range.
- Do not promote a learner based only on an out-of-band copy; it must catch up under the leader and enter through committed configuration entries.
- Do not use a control-plane liveness flag to remove a voter from quorum calculation.
- Do not let removed replicas serve strong reads or accept proposals after final removal.

> **Open decision — leader transfer:** planned maintenance should either transfer leadership using a term-fenced protocol before removal or allow election after removal. V1 must define the transfer timeout and fallback behavior before enabling automated drains.

## Snapshots and log compaction

A snapshot represents a deterministic state machine at a specific `lastIncludedIndex`, `lastIncludedTerm`, range descriptor generation, and Raft configuration. A follower installs it only after validating identity, bounds, checksum, and index/term compatibility, then discards superseded log prefix. The leader must retain enough log/snapshot history for every active learner and voter; compaction is constrained by their match indices and an operational catch-up policy.

Snapshots are transport artifacts, not independent authorities. Their manifest and installation are persisted atomically as described in [storage and recovery](05-storage-and-recovery.md). A snapshot from a different `range_id`, key bounds, or configuration is rejected.
