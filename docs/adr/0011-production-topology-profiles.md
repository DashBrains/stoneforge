# ADR 0011: Production topology profiles

- **Status:** Proposed
- **Date:** 2026-08-29
- **Release impact:** No topology beyond the current distinct-zone production policy may claim full production redundancy until this product decision is accepted.

## Context

The current design requires RF=3 data voters and metadata voters in distinct zones and fails closed when that rule cannot be satisfied. `UnsafeTopology` covers single-node and co-located deployments. Gate A selected no rack or host production profile: those modes remain development-only, and the only selected production profile and its conditional failure claim are stated below.

## Gate-A selected profile requirements

The selected Proposed profile defines:

1. every production-supported profile and its required topology label level;
2. distinct-value requirements for data and metadata voters;
3. the failure tolerance each profile may truthfully advertise;
4. whether metadata uses the same or a stricter profile;
5. validation and audit of missing, duplicate, stale, or dishonest labels;
6. migration between profiles without weakening current range safety;
7. readiness, repair, bootstrap, drain, and placement behavior per profile; and
8. the classification of one- and two-domain deployments as unsupported, development-only, or an explicit reduced-redundancy mode.

## Preserved current policy

**Gate-A selected direction:** support exactly one production profile: RF=3 data voters and RF=3 metadata voters across three verified zones, with one voter per zone. It may claim tolerance only for one voter or one zone loss while the remaining quorum and stated storage/network assumptions hold. Rack-, host-, one-domain, and two-domain modes remain development-only `UnsafeTopology` modes; placement remains fail-closed and reference testing remains three-zone. This selection makes no production-readiness claim and does not change the Proposed status or release impact; the required evidence remains planned.

## Required verification

Any accepted profile requires placement, repair, bootstrap, drain, failure-injection, and operational-readiness tests proving that unsatisfied constraints remain visible and never silently relax. Availability claims must name the profile and failed domain level.
