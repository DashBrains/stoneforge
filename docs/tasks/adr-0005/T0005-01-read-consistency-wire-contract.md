# T0005-01 — `ReadConsistency` wire contract

| Field | Value |
| --- | --- |
| ADR | [0005 — Read consistency contract](../../adr/0005-read-consistency-contract.md) |
| Decision package | — (Accepted ADR, no Gate-A package) |
| Bundle | Foundational |
| Type | Build |
| Status | Not Started |
| Depends on | T0002-02 |

## Scope

Wire the `ReadConsistency` enum and request/response header fields from `client-v1.proto` into the request path. The server rejects `READ_CONSISTENCY_UNSPECIFIED` with `INVALID_ARGUMENT`; there is no unlabelled server default.

## Acceptance criteria

- [ ] `UNSPECIFIED` is rejected with `INVALID_ARGUMENT` for every read path (`Get`, `Scan`).
- [ ] Response headers carry range ID, descriptor generation, routing epoch, serving replica, applied index, known commit index, and observed age fields.
- [ ] Covered by an API-conformance test asserting the server never silently chooses a mode.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from ADR 0005 and `client-v1.proto`. |
