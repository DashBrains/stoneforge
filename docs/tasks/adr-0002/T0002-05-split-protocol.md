# T0002-05 — Split protocol

| Field | Value |
| --- | --- |
| ADR | [0002 — Range sharding and descriptor epochs](../../adr/0002-range-sharding-and-descriptor-epochs.md) |
| Decision package | — (Accepted ADR; detailed in [range lifecycle and splits](../../architecture/04-range-lifecycle-and-splits.md)) |
| Bundle | Foundational |
| Type | Build |
| Status | Blocked |
| Depends on | T0002-03, T0004-04, T0003-02 |

## Scope

Implement the V1 split protocol: plan → prepare replicas → fence in parent Raft (`SplitFence`) → materialize a checkpoint cut at the fence index → bootstrap child Raft groups from that cut → publish children atomically in the directory → retire the parent, per [range lifecycle and splits](../../architecture/04-range-lifecycle-and-splits.md).

## Acceptance criteria

- [ ] Post-publication children cover exactly the parent interval with no gap or overlap.
- [ ] Every parent command committed through the fence index appears exactly once in the correct child's state.
- [ ] No user command at an index after the fence becomes visible in parent or children.
- [ ] Retrying a request that races the split (before/during/after cutover) preserves exactly one logical result.
- [ ] Crash/restart of any participant before/after each step produces either the pre-split serving parent or a recoverable fenced transition — never two serving owners.
- [ ] This is the mechanism T0007-05 (idempotency split handoff), T0010-04 (backup pin interlocks), and T0012 (descriptor publication) all build against.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Added after being found missing from the foundational list while scoping T0007-05 — closes a dangling dependency reference. |
| 2026-09-03 | implementer | Blocked | T0002-01/02/03 (this task's ADR-0002-internal dependency) are now `Implemented`, but T0004-04 (storage-engine namespace layout) and T0003-02 (consensus-adapter contract) do not exist yet — ADR 0003/0004 have no implemented tasks at all yet. The split protocol needs a real Raft group to fence and a real storage checkpoint mechanism to cut against; neither exists. Correctly blocked, not started, pending those ADRs' foundational tasks. |
