# T0002-02 — Range descriptor model

| Field | Value |
| --- | --- |
| ADR | [0002 — Range sharding and descriptor epochs](../../adr/0002-range-sharding-and-descriptor-epochs.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Not Started |
| Depends on | T0002-01 |

## Scope

Implement the `RangeDescriptor` data model (range_id, namespace, start/end key, descriptor_generation, routing_epoch, replicas, raft_configuration_id, state, parent_range_id) and its serialization, per [routing and control plane](../../architecture/02-routing-and-control-plane.md) and `client-v1.proto`/`admin-v1.proto`'s `RangeDescriptor` message.

## Acceptance criteria

- [ ] Descriptor type matches the field set in the proto designs; unbounded end is represented structurally, not by a reserved byte sequence.
- [ ] `range_id` is immutable for the life of the range; generation is monotonically increasing per descriptor.
- [ ] Serialization round-trips losslessly and is covered by a unit test including the unbounded-end case.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0002 and [routing and control plane](../../architecture/02-routing-and-control-plane.md). |
