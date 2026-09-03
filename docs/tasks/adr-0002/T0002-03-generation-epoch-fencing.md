# T0002-03 — Generation/epoch fencing logic

| Field | Value |
| --- | --- |
| ADR | [0002 — Range sharding and descriptor epochs](../../adr/0002-range-sharding-and-descriptor-epochs.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Implemented |
| Depends on | T0002-02 |

## Scope

Implement the request-fencing rule: a replica rejects a mismatched range ID or descriptor generation, and may accept an older global routing epoch only when the matching generation proves the range's ownership/bounds/membership/serving state are unchanged. Applies to both client requests and admin operations.

## Implementation notes

`DescriptorFence.evaluate(current: RangeDescriptor, request: RequestFence): FenceDecision` (`range-replica`, same package as T0002-02) is a pure function implementing ADR 0002 invariants 2–3 exactly:

- mismatched `rangeId` → `Rejected(WRONG_RANGE_ID, currentDescriptor = null)` — checked first, regardless of generation/epoch. `currentDescriptor` is deliberately `null` here: a request addressed to a different range ID isn't "about" this range, so disclosing this replica's own descriptor would not be the useful information the caller needs.
- matching `rangeId` but mismatched `generation` → `Rejected(STALE_GENERATION, currentDescriptor = current)` — the current descriptor is disclosed so the caller can refresh and retry.
- matching `rangeId` and `generation` → `Accepted`, regardless of `request.routingEpoch`. Per ADR 0002's exact wording ("may accept an older global routing epoch only when the matching generation proves..."), a matching generation is both necessary and sufficient — `routingEpoch` fences the directory as a whole, not this one range's admission decision, so it is intentionally never compared.

Deliberately pure/side-effect-free with no logging of its own — matching T0002-01's comparator/codec — since there is no request-handling infrastructure yet for it to be wired into; a future call site owns the request's tracing span and logs around this decision, the same way it will call `DescriptorFence.evaluate`.

`DescriptorFenceTest` covers all three required scenarios (matching generation with an older epoch → accept; matching generation with the current epoch → accept; stale generation → reject with descriptor disclosed; wrong range ID → reject with no descriptor disclosed, including with an otherwise-matching generation/epoch to prove range-ID mismatch dominates). Verified via `./gradlew :range-replica:test` (5/5 passing, confirmed in the JUnit XML report) and `./gradlew build` (all modules, `BUILD SUCCESSFUL`).

## Acceptance criteria

- [x] A request with a stale generation is rejected with a stale-route response carrying the current descriptor when safe to disclose.
- [x] A request with an older global epoch but matching generation is accepted.
- [x] A request with a mismatched range ID is rejected regardless of epoch/generation.
- [x] Unit tests cover: matching generation/older epoch (accept), stale generation (reject), wrong range ID (reject).

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0002 invariants 2–3. |
| 2026-09-03 | implementer | Implemented | `DescriptorFence`/`RequestFence`/`FenceDecision`/`RejectReason` added to `range-replica`. `./gradlew :range-replica:test` (5/5) and `./gradlew build` both pass locally. Not yet independently audited. |
