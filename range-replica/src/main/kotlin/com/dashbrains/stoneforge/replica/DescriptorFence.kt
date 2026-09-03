package com.dashbrains.stoneforge.replica

import com.dashbrains.stoneforge.storage.ByteKey

/**
 * The range-identity/generation/routing-epoch/target-key tuple a client or router
 * attaches to every range-addressed operation, per ADR 0002 and
 * `docs/architecture/02-routing-and-control-plane.md`'s "Preconditions and response
 * metadata." [namespace]/[key] are what let [DescriptorFence] check ADR 0002
 * invariant 2's full text -- "a replica whose committed descriptor **contains its
 * namespace/key** and matches the request's range ID" -- not only range ID and
 * generation.
 */
data class RequestFence(
    val rangeId: ULong,
    val generation: ULong,
    val routingEpoch: ULong,
    val namespace: ByteKey,
    val key: ByteKey,
)

enum class RejectReason { WRONG_RANGE_ID, STALE_GENERATION, KEY_OUT_OF_RANGE }

sealed interface FenceDecision {
    data object Accepted : FenceDecision

    /**
     * [currentDescriptor] is the descriptor to disclose to the caller so it can
     * refresh and retry, or `null` when disclosing this replica's own descriptor
     * would not be meaningful — a request addressed to the wrong range ID is not
     * "about" this range at all, so this replica's descriptor is not the information
     * the caller needs.
     */
    data class Rejected(val reason: RejectReason, val currentDescriptor: RangeDescriptor?) : FenceDecision
}

/**
 * ADR 0002's request-fencing rule, invariant 2/3: "A request is applied only by a
 * replica whose committed descriptor contains its namespace/key and matches the
 * request's range ID and descriptor generation." / "An older routing epoch is
 * accepted only when the matching descriptor generation proves the addressed range is
 * unchanged."
 *
 * This is deliberately a pure function with no logging/tracing of its own: it is
 * domain logic a future request-handling call site (which owns the request's tracing
 * span and structured-log context) will call and log around, matching how
 * [com.dashbrains.stoneforge.storage.UnsignedLexicographicByteArrayComparator] and
 * [RangeDescriptorCodec] are pure too. There is no client-API/admin-plane
 * request-handling infrastructure anywhere in the project yet for this to be wired
 * into as an actual admission gate — that integration is real, necessary follow-on
 * work with no task ID assigned to it yet in the tracker (flagged here rather than
 * silently assumed complete), not something this Foundational task can build in
 * isolation without a request-handling layer to integrate into.
 */
object DescriptorFence {
    fun evaluate(current: RangeDescriptor, request: RequestFence): FenceDecision {
        if (request.rangeId != current.rangeId) {
            return FenceDecision.Rejected(RejectReason.WRONG_RANGE_ID, currentDescriptor = null)
        }
        if (request.generation != current.generation) {
            return FenceDecision.Rejected(RejectReason.STALE_GENERATION, currentDescriptor = current)
        }
        // Matching range ID and generation is sufficient for the identity/generation
        // fence itself: per ADR 0002, the matching generation alone already proves
        // this range's ownership, bounds, membership, and serving state are
        // unchanged, so an older request.routingEpoch is accepted without comparison
        // -- routing_epoch fences the directory as a whole, not this one range's
        // admission decision. Key containment is a separate, additional check below.
        if (!current.contains(request.namespace, request.key)) {
            return FenceDecision.Rejected(RejectReason.KEY_OUT_OF_RANGE, currentDescriptor = current)
        }
        return FenceDecision.Accepted
    }

    private fun RangeDescriptor.contains(namespace: ByteKey, key: ByteKey): Boolean {
        if (namespace != this.namespace) return false
        if (key < startKey) return false
        val end = endKey
        return end == null || key < end
    }
}
