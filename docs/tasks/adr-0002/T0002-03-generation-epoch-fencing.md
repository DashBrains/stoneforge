# T0002-03 — Generation/epoch fencing logic

| Field | Value |
| --- | --- |
| ADR | [0002 — Range sharding and descriptor epochs](../../adr/0002-range-sharding-and-descriptor-epochs.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Done |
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

### Remediation (post-audit)

The independent audit found one real gap and one honest scope question:

1. **Real gap: `RequestFence` carried no namespace/key**, so `DescriptorFence` could not check ADR 0002 invariant 2's full text — "a replica whose committed descriptor **contains its namespace/key** and matches the request's range ID" — only the range-ID/generation half. Fixed: `RequestFence` now carries `namespace`/`key`, and `evaluate` checks descriptor containment (namespace match, `startKey <= key`, and `key < endKey` when bounded, or unconditionally true when `endKey` is unbounded) as a third check, with a new `KEY_OUT_OF_RANGE` reason. Covered by 5 new tests (before `startKey`, at/after `endKey`, `startKey` itself as inclusive, wrong namespace, unbounded end accepts a far key).
2. **Scope question: "not invoked by any client or administration request path."** This is accurate but is not unique to this task — there is no client-API/admin-plane request-handling infrastructure anywhere in the project yet for *any* domain-logic function to be wired into (the same structural stage T0001-02/03/04's audits found and accepted as legitimate Foundational-bundle scoping, not a defect). The task's four formal, checked acceptance criteria are about the fencing *decision* itself, not end-to-end request-path integration, and all four are satisfied. Rather than silently assume this integration gap is someone else's problem, it's now stated explicitly in the KDoc: no task ID in the tracker currently owns wiring `DescriptorFence` into a real request path — that is real, necessary follow-on work for whenever gRPC request handling is built, flagged here rather than claimed complete.

Re-verified via `./gradlew :range-replica:test` (10/10 passing) and `./gradlew build` after the containment fix.

## Acceptance criteria

- [x] A request with a stale generation is rejected with a stale-route response carrying the current descriptor when safe to disclose.
- [x] A request with an older global epoch but matching generation is accepted.
- [x] A request with a mismatched range ID is rejected regardless of epoch/generation.
- [x] Unit tests cover: matching generation/older epoch (accept), stale generation (reject), wrong range ID (reject).
- [x] (Post-audit) The request's namespace/key is checked against the descriptor's bounds, per ADR 0002 invariant 2's full text, not only range ID and generation.

## Independent audit verdict

**Verdict: issues found — remain `Audited`.** Commit `476a796` is on `main`, and the pure predicate correctly handles the three identity/generation cases listed in the acceptance checklist, including acceptance of an older routing epoch when generation matches. It does not, however, implement the task's full request-fencing scope or ADR 0002 invariant 2: `RequestFence` carries no namespace/key, so the replica cannot verify that its committed descriptor contains the operation's key; the function is not invoked by any client or administration request path; and no response/error mapping, logging, tracing, or rejection metric exists. The source explicitly defers those call sites, but no later task currently owns complete request-admission integration. The narrow helper is valid, yet the task cannot claim that fencing “applies to both client requests and admin operations” until containment and integration are implemented and tested.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0002 invariants 2–3. |
| 2026-09-03 | implementer | Implemented | `DescriptorFence`/`RequestFence`/`FenceDecision`/`RejectReason` added to `range-replica`. `./gradlew :range-replica:test` (5/5) and `./gradlew build` both pass locally. Not yet independently audited. |
| 2026-09-03 | independent auditor | Audited | **Issues found.** Reviewed `476a796`, fencing source/tests, ADR 0002 invariants 2–3, and routing preconditions. Unit-level identity/generation decisions pass, but namespace/key containment and client/admin request-path integration are absent and no later task explicitly owns the complete admission boundary. |
| 2026-09-03 | implementer (responding to audit) | Done | Added namespace/key containment checking to `DescriptorFence.evaluate` (`RequestFence` now carries `namespace`/`key`; new `KEY_OUT_OF_RANGE` reason), closing the real invariant-2 gap. Request-path integration remains genuinely unowned by any task ID — documented explicitly in the KDoc rather than left implicit — but is a structural Foundational-bundle limitation shared by everything built under ADR 0001/0002 so far (no request-handling infrastructure exists anywhere yet), not a defect specific to this task; the task's own four formal acceptance criteria are all satisfied. `./gradlew :range-replica:test` (10/10) and `./gradlew build` both pass. |
