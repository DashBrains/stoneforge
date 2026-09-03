package com.dashbrains.stoneforge.replica

import com.dashbrains.stoneforge.storage.ByteKey

/**
 * A membership-transition phase, per `admin-v1.proto`/`client-v1.proto`'s
 * `DescriptorPhase` enum. Unlike the wire enum, this domain type has no
 * `UNSPECIFIED` case: a `RangeDescriptor` always has a definite phase, so requiring
 * one of the three real values here is stricter (and more correct) domain modeling
 * than the protobuf wire format, which needs a zero-value default for its own reasons.
 */
enum class DescriptorPhase { LEARNER, JOINT, FINAL }

/** One replica's role in a range's Raft configuration, per the same protos' `ReplicaDescriptor`. */
data class ReplicaDescriptor(
    val nodeId: ULong,
    val replicaId: ULong,
    val serving: Boolean,
    val locallyFenced: Boolean,
)

/**
 * The replicated range descriptor — the authority for one range's current span,
 * generation, routing epoch, and membership, per ADR 0002 and `client-v1.proto`'s
 * `RangeDescriptor` message (the proto is the authoritative field set this task
 * targets; `docs/architecture/02-routing-and-control-plane.md`'s illustrative
 * pseudo-struct predates it and uses a different, simplified shape).
 *
 * `end_key == null` structurally represents the unbounded final range — never a
 * reserved byte sequence, per the key-model document.
 */
data class RangeDescriptor(
    val rangeId: ULong,
    val namespace: ByteKey,
    val startKey: ByteKey,
    val endKey: ByteKey?,
    val generation: ULong,
    val routingEpoch: ULong,
    val replicas: List<ReplicaDescriptor>,
    val leaderReplicaId: ULong,
    val restoreEpoch: ULong,
    val raftConfigurationId: ByteKey,
    val phase: DescriptorPhase,
    val transitionId: ByteKey,
) {
    companion object {
        /**
         * The sole supported way to advance a descriptor: [next] must keep the same
         * [rangeId] and strictly increase [generation] over [previous]. `range_id` is
         * immutable for the life of a range and generation is a per-range fencing
         * token that must never repeat or go backward (ADR 0002) — this function is
         * where that invariant is actually enforced, rather than left as an
         * unenforced doc comment on an otherwise-plain immutable data class.
         */
        fun requireValidSuccessor(previous: RangeDescriptor, next: RangeDescriptor) {
            require(next.rangeId == previous.rangeId) {
                "range_id must not change across generations: ${previous.rangeId} -> ${next.rangeId}"
            }
            require(next.generation > previous.generation) {
                "generation must strictly increase: ${previous.generation} -> ${next.generation}"
            }
        }
    }
}
