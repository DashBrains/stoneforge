package com.dashbrains.stoneforge.replica

import com.dashbrains.stoneforge.storage.ByteKey

/**
 * The system range's fixed, reserved identity — distinguishes it from any user range
 * directly in the descriptor model, per `docs/architecture/06-control-plane.md`'s
 * "one metadata range per cluster" V1 target. This is a deliberate reservation, not an
 * "absent" sentinel: `RangeDescriptor.rangeId` is a non-nullable `ULong` with no
 * concept of "unset."
 *
 * Nothing in this codebase can yet stop an unrelated caller from directly constructing
 * a `RangeDescriptor(rangeId = 0uL, ...)` — `RangeDescriptor`'s constructor is public
 * (needed for e.g. decoding one from storage), and there is no range-ID allocator or
 * registry anywhere in the project yet to check a *newly created* descriptor's ID
 * against. [requireUserRangeId] is the guard a future allocator is expected to call on
 * every ID it hands out; it is not, by itself, a substitute for that allocator
 * existing.
 */
val SYSTEM_RANGE_ID: ULong = 0uL

/**
 * The reserved metadata namespace the system range serves — fixed, not
 * caller-configurable. A namespace accepted as free-form input would not be
 * "reserved" in any enforceable sense; hardcoding it here is what makes the system
 * range's namespace actually distinguishable from a user-chosen one, per this task's
 * acceptance criterion.
 */
val SYSTEM_NAMESPACE: ByteKey = ByteKey.of("system".toByteArray(Charsets.UTF_8))

fun isSystemRange(descriptor: RangeDescriptor): Boolean = descriptor.rangeId == SYSTEM_RANGE_ID

/** Throws if [rangeId] is the reserved system-range ID — the guard a future range-ID allocator must call before assigning an ID to a user range. */
fun requireUserRangeId(rangeId: ULong) {
    require(rangeId != SYSTEM_RANGE_ID) { "range_id $SYSTEM_RANGE_ID is reserved for the system range and cannot be assigned to a user range" }
}

/**
 * Static bootstrap configuration an operator supplies out of band to seed the system
 * range's initial descriptor — sourced from configuration, never discovered, per
 * `docs/architecture/06-control-plane.md`'s control-plane document. There is no
 * `namespace` field: the system range's namespace is [SYSTEM_NAMESPACE], fixed, not
 * something a caller supplies.
 */
data class SystemRangeBootstrapConfig(
    val initialReplicas: List<ReplicaDescriptor>,
    val raftConfigurationId: ByteKey,
)

/**
 * Builds the one system-range descriptor for a cluster from static bootstrap
 * configuration. Its span covers the whole reserved metadata namespace (unbounded
 * start/end) since it is the sole range in that namespace at genesis.
 *
 * This is a deterministic, stateless *builder*: calling it twice with the same
 * configuration produces two equal (`==`) descriptor values, and nothing here
 * prevents it from being called more than once. "One system range per cluster" is not
 * a property this pure function can or should enforce by inventing premature global
 * mutable state — a real cluster forms exactly once, through the operator-rooted
 * genesis/bootstrap protocol ADR 0002/0015 describe (not yet implemented), which is
 * what is actually responsible for consuming this builder exactly one time during real
 * cluster formation. Likewise, "later user-range descriptors are published only
 * through the system range" is a property of that same not-yet-built publication
 * mechanism, not of this factory: nothing in the project stops a caller from
 * constructing an unrelated `RangeDescriptor` directly (including one with
 * `rangeId = 0`) today, since there is no allocator or directory authority yet to
 * check against — see [isSystemRange]/[requireUserRangeId] for the guard that future
 * code is expected to call once one exists.
 */
object SystemRangeBootstrap {
    fun descriptor(config: SystemRangeBootstrapConfig): RangeDescriptor {
        require(config.initialReplicas.isNotEmpty()) { "system range bootstrap requires at least one initial replica" }
        return RangeDescriptor(
            rangeId = SYSTEM_RANGE_ID,
            namespace = SYSTEM_NAMESPACE,
            startKey = ByteKey.EMPTY,
            endKey = null,
            generation = 1uL,
            routingEpoch = 1uL,
            replicas = config.initialReplicas,
            leaderReplicaId = config.initialReplicas.first().replicaId,
            restoreEpoch = 1uL,
            raftConfigurationId = config.raftConfigurationId,
            phase = DescriptorPhase.FINAL,
            transitionId = ByteKey.EMPTY,
        )
    }
}
