# T0016-03 — Amplification accounting

| Field | Value |
| --- | --- |
| ADR | [0016 — Resource limits and admission contract](../../adr/0016-resource-limits-and-admission-contract.md) |
| Decision package | [Retention, limits, and admission](../../decisions/0007-0016-retention-limits-decision-package.md) §8 |
| Bundle | A3 |
| Type | Build |
| Status | Not Started |
| Depends on | T0016-02 |

## Scope

Account for encoded rather than only logical bytes at every admission boundary, including framing, internal namespace encoding, predicates, idempotency identity/fingerprint/result metadata, response headers, and compression/decompression expansion.

## Acceptance criteria

- [ ] Amplification accounting is measured and exposed per boundary (ingress, Raft entry, peer envelope, snapshot chunk, response).
- [ ] Worst-case expansion (framing + namespace encoding + idempotency metadata) is included in the enforced limit, not just the logical payload.
- [ ] Feeds T0013-01's benchmark harness inputs.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Retention, limits, and admission §8](../../decisions/0007-0016-retention-limits-decision-package.md). |
