package com.dashbrains.stoneforge.consensus

/**
 * ADR 0001 module boundary marker: isolates the selected Raft library from range
 * state-machine code and exposes durable-log, message, tick, and membership
 * primitives. No behavior yet (T0001-01); the full contract (propose, persist,
 * snapshot, tick, membership, readiness) is defined in T0003-01, with no candidate
 * library type ever appearing in this module's public signature per ADR 0003.
 */
interface ConsensusAdapter
