package com.dashbrains.stoneforge.replica

import com.dashbrains.stoneforge.storage.ByteKey

/**
 * The system range's fixed, reserved identity — distinguishes it from any user range
 * directly in the descriptor model, per `docs/architecture/06-control-plane.md`'s
 * "one metadata range per cluster" V1 target. This is a deliberate reservation, not an
 * "absent" sentinel: `RangeDescriptor.rangeId` is a non-nullable `ULong` with no
 * concept of "unset," so `0` is never produced by anything other than this constant.
 * A future range-ID allocator (out of this task's scope) is responsible for never
 * assigning `0` to a user range.
 */
val SYSTEM_RANGE_ID: ULong = 0uL

/**
 * Static bootstrap configuration an operator supplies out of band to seed the system
 * range's initial descriptor — sourced from configuration, never discovered, per
 * `docs/architecture/06-control-plane.md`'s control-plane document.
 */
data class SystemRangeBootstrapConfig(
    val namespace: ByteKey,
    val initialReplicas: List<ReplicaDescriptor>,
    val raftConfigurationId: ByteKey,
)

/**
 * Builds the one system-range descriptor for a cluster from static bootstrap
 * configuration. Its span covers the whole reserved metadata namespace (unbounded
 * start/end) since it is the sole range in that namespace at genesis.
 *
 * "Later user-range descriptors are published only through the system range, never
 * independently" is satisfied structurally right now: this is the only
 * range-descriptor-producing code in the project so far, so there is no competing
 * publication path to violate the invariant. A real publication/replication mechanism
 * (and the enforcement that would come with it) lands with later control-plane tasks.
 */
object SystemRangeBootstrap {
    fun descriptor(config: SystemRangeBootstrapConfig): RangeDescriptor {
        require(config.initialReplicas.isNotEmpty()) { "system range bootstrap requires at least one initial replica" }
        return RangeDescriptor(
            rangeId = SYSTEM_RANGE_ID,
            namespace = config.namespace,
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
