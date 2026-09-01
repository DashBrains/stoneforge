package com.dashbrains.stoneforge.replica

/**
 * ADR 0001 module boundary marker: owns a single range's replicated state machine,
 * Raft lifecycle, read-consistency policy, and split state transitions (range merging
 * is a deferred future extension). Reaches storage only through this module or
 * consensus-adapter, never directly from client-api/routing/admin-plane. No behavior
 * yet (T0001-01).
 */
interface RangeReplica
