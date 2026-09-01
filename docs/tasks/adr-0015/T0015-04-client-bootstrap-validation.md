# T0015-04 — Client bootstrap validation

| Field | Value |
| --- | --- |
| ADR | [0015 — Bootstrap discovery and authentication](../../adr/0015-bootstrap-discovery-and-authentication.md) |
| Decision package | [Bootstrap authority](../../decisions/0015-bootstrap-authority-decision-package.md) §8 "Client bootstrap" |
| Bundle | A1 |
| Type | Build |
| Status | Not Started |
| Depends on | T0015-01 |

## Scope

Implement client-side validation: a client configured with the cluster CA bundle and initial system-range endpoints validates the server's certificate chain and cluster ID on every response, including every redirect, and never trusts an endpoint that doesn't chain to the configured CA under the expected cluster ID. No TOFU fallback.

## Acceptance criteria

- [ ] A client rejects any redirect that doesn't revalidate against the configured CA/cluster ID.
- [ ] No code path silently falls back to trust-on-first-use or skips chain/identity validation.
- [ ] A reduced-verification test profile, if it exists, requires an explicit `non_production=true` artifact and is network-isolated — never reachable from a production listener.

## Audit log

| Date | Actor | Status → | Note |
| --- | --- | --- | --- |
| 2026-09-01 | task breakdown | Not Started | Created from [Bootstrap authority §8](../../decisions/0015-bootstrap-authority-decision-package.md), the fail-closed invariant. |
