# ADR 0012: Reconfiguration publication and fencing

- **Status:** Proposed
- **Date:** 2026-08-29
- **Release impact:** Membership automation must not be enabled until directory publication is reconciled with committed joint consensus.

## Context

Raft voter replacement commits `ConfigJoint(old, new)` and then `ConfigFinal(new)`. The directory separately publishes replica assignments, `descriptor_generation`, `routing_epoch`, and `raft_configuration_id`. Before the Gate-A application, the relationship between those internal consensus phases and client-visible descriptor publication was not defined consistently across the documents.

Client requests do not calculate quorum, but a matching generation must have a precise meaning during an in-progress transition. Metadata intent also cannot override the range's committed Raft configuration. The events selected here for descriptor and epoch advancement constrain allocation frequency, contention, and recovery in [ADR 0009](0009-routing-epoch-allocation.md).

## Gate-A selected mapping requirements

The selected Proposed mapping defines:

1. the range Raft log as source of truth for committed `ConfigJoint` and `ConfigFinal`;
2. the meaning and publication timing of `raft_configuration_id`;
3. which learners, voters, and serving replicas appear in each descriptor during learner catch-up, joint configuration, and finalization;
4. the exact commits at which `descriptor_generation` and `routing_epoch` advance;
5. what a matching client generation proves while reconfiguration is in progress;
6. how removed replicas are fenced before cleanup;
7. how metadata intent reconciles after crash, retry, leader change, or partial workflow completion; and
8. whether any additional client-visible field is necessary.

**Gate-A selected direction:** use committed-phase publication with the transaction-local allocator selected jointly in ADR 0009. A durable `ReconfigurationIntent` is orchestration only; committed range `ConfigJoint` and `ConfigFinal` remain authoritative. Learners may be published non-serving; a committed joint configuration publishes its exact `raft_configuration_id`, roles, generation, and epoch, with removed-in-final voters `DRAINING` and non-serving; finalization publishes the final configuration and fences removed replicas. A matching generation proves only the published phase, not final membership unless the descriptor identifies `FINAL`. The required internal/admin representation must distinguish learner, draining/non-serving, joint, and final roles. This selection does not enable membership automation or change the Proposed status or release impact; all verification remains planned.

## Required invariants

- Metadata intent never changes the active Raft quorum by itself.
- The directory never advertises a replica as safely serving before the range protocol permits it.
- A stale client cannot use an old descriptor to reach a removed replica after finalization.
- Recovery converges metadata intent and committed configuration without replaying an unrelated configuration change.
- At most one unfinalized voter-set transition exists per range.

## Required verification

Tests must inject failures around learner assignment, `ConfigJoint`, directory publication, `ConfigFinal`, removal fencing, metadata leader change, range leader change, and unknown administrative responses. They must assert both committed-quorum safety and the documented meaning of a matching client generation at every phase.
