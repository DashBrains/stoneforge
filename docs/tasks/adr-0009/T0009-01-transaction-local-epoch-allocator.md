# T0009-01 — Transaction-local epoch allocator

| Field | Value |
| --- | --- |
| ADR | [0009 — Routing epoch allocation](../../adr/0009-routing-epoch-allocation.md) |
| Decision package | [Transition and routing epochs](../../decisions/0012-0009-transition-epoch-decision-package.md) §8.3 |
| Bundle | B1 |
| Type | Build |
| Status | Not Started |
| Depends on | T0012-02 |

## Scope

Implement `next_routing_epoch` persisted in the system range: every directory transaction that changes published descriptors conditionally reads the counter, assigns it to the whole change set, writes descriptors plus an audit record `(epoch, transaction_id, descriptor digests)`, then increments the counter — all in one committed metadata entry. Durable epoch identity is `(restore_epoch, routing_epoch)`; epoch 0 is reserved.

## Acceptance criteria

- [ ] Epoch allocation and descriptor publication commit atomically — no window where one exists without the other.
- [ ] A retry reuses `transaction_id`; a committed-but-unacknowledged attempt is discovered, never duplicated.
- [ ] Epoch 0 is never published; allocation is strictly increasing within one restore epoch.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Transition and routing epochs §8.3](../../decisions/0012-0009-transition-epoch-decision-package.md). |
