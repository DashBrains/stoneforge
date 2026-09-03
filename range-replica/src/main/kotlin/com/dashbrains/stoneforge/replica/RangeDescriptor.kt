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

/**
 * A replica's Raft-configuration role, per `admin-v1.proto`'s `ReplicaRole` enum
 * (`client-v1.proto` has no equivalent — see [ReplicaDescriptor]'s doc). No
 * `UNSPECIFIED` case, for the same reason [DescriptorPhase] has none.
 */
enum class ReplicaRole { VOTER, LEARNER, DRAINING }

/**
 * One replica's identity, network location, and Raft-configuration role.
 *
 * `client-v1.proto` and `admin-v1.proto` each declare a `ReplicaDescriptor` message
 * with the *same name but different fields*: the client-facing one carries `address`
 * (field 3) and no `role`; the admin-facing one carries `role` (field 3) and no
 * `address`. Neither proto alone is "the" authoritative field set. This domain type
 * is deliberately the union of both — a real replica genuinely has both a network
 * address (needed to connect to it) and a Raft role (needed to know its membership
 * status) — rather than picking one wire projection and calling it authoritative.
 * A future protobuf-mapping layer projects this down to whichever subset each wire
 * message needs.
 */
data class ReplicaDescriptor(
    val nodeId: ULong,
    val replicaId: ULong,
    val address: String,
    val role: ReplicaRole,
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
         * The validation rule a descriptor transition must satisfy: [next] must keep
         * the same [rangeId] and strictly increase [generation] over [previous].
         * Calling this directly does not, by itself, stop a caller from constructing
         * or `copy()`-ing a `RangeDescriptor` that skips it — `RangeDescriptor` is a
         * plain immutable value with a public constructor (needed for e.g. decoding
         * one from storage), so no single value type can structurally prevent an
         * unrelated caller from fabricating an invalid sequence. [RangeDescriptorState]
         * is the actual enforced gate: it is the sole place in this codebase where an
         * *existing* range's descriptor can be advanced, and it calls this rule
         * internally on every transition.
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

/**
 * Owns exactly one range's current descriptor and is the sole enforced boundary for
 * advancing it. [current] can only change through [advanceTo], which validates
 * [RangeDescriptor.requireValidSuccessor] before accepting the replacement — this is
 * what makes "generation is monotonically increasing per descriptor" an actually
 * enforced invariant for a range's *live* descriptor, rather than a validation
 * function any caller could route around by handing a hand-built `RangeDescriptor` to
 * unrelated code. A future replica implementation is expected to hold exactly one of
 * these per range it serves.
 */
class RangeDescriptorState private constructor(current: RangeDescriptor) {

    @Volatile
    var current: RangeDescriptor = current
        private set

    @Synchronized
    fun advanceTo(next: RangeDescriptor) {
        RangeDescriptor.requireValidSuccessor(current, next)
        current = next
    }

    companion object {
        fun initial(descriptor: RangeDescriptor): RangeDescriptorState = RangeDescriptorState(descriptor)
    }
}
