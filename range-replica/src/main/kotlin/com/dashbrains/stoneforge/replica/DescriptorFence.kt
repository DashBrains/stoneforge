package com.dashbrains.stoneforge.replica

/**
 * The range-identity/generation/routing-epoch triple a client or router attaches to
 * every range-addressed operation, per ADR 0002 and
 * `docs/architecture/02-routing-and-control-plane.md`'s "Preconditions and response
 * metadata."
 */
data class RequestFence(val rangeId: ULong, val generation: ULong, val routingEpoch: ULong)

enum class RejectReason { WRONG_RANGE_ID, STALE_GENERATION }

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
 * replica whose committed descriptor contains its ... range ID and matches the
 * request's ... descriptor generation." / "An older routing epoch is accepted only
 * when the matching descriptor generation proves the addressed range is unchanged."
 *
 * This is deliberately a pure function with no logging/tracing of its own: it is
 * domain logic a future request-handling call site (which owns the request's tracing
 * span and structured-log context) will call and log around, matching how
 * [com.dashbrains.stoneforge.storage.UnsignedLexicographicByteArrayComparator] and
 * [RangeDescriptorCodec] are pure too. There is no server/request-handling
 * infrastructure yet for this to be wired into (that lands with later tasks).
 */
object DescriptorFence {
    fun evaluate(current: RangeDescriptor, request: RequestFence): FenceDecision {
        if (request.rangeId != current.rangeId) {
            return FenceDecision.Rejected(RejectReason.WRONG_RANGE_ID, currentDescriptor = null)
        }
        if (request.generation != current.generation) {
            return FenceDecision.Rejected(RejectReason.STALE_GENERATION, currentDescriptor = current)
        }
        // Matching range ID and generation is both necessary and sufficient: per ADR
        // 0002, the matching generation alone already proves this range's ownership,
        // bounds, membership, and serving state are unchanged, so an older
        // request.routingEpoch is accepted without comparison -- routing_epoch fences
        // the directory as a whole, not this one range's admission decision.
        return FenceDecision.Accepted
    }
}
