# T0002-03 — Generation/epoch fencing logic

| Field | Value |
| --- | --- |
| ADR | [0002 — Range sharding and descriptor epochs](../../adr/0002-range-sharding-and-descriptor-epochs.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Not Started |
| Depends on | T0002-02 |

## Scope

Implement the request-fencing rule: a replica rejects a mismatched range ID or descriptor generation, and may accept an older global routing epoch only when the matching generation proves the range's ownership/bounds/membership/serving state are unchanged. Applies to both client requests and admin operations.

## Acceptance criteria

- [ ] A request with a stale generation is rejected with a stale-route response carrying the current descriptor when safe to disclose.
- [ ] A request with an older global epoch but matching generation is accepted.
- [ ] A request with a mismatched range ID is rejected regardless of epoch/generation.
- [ ] Unit tests cover: matching generation/older epoch (accept), stale generation (reject), wrong range ID (reject).

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0002 invariants 2–3. |
