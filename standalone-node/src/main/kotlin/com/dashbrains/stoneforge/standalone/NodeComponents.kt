package com.dashbrains.stoneforge.standalone

import com.dashbrains.stoneforge.admin.AdminPlane
import com.dashbrains.stoneforge.clientapi.ClientApi
import com.dashbrains.stoneforge.consensus.ConsensusAdapter
import com.dashbrains.stoneforge.replica.RangeReplica
import com.dashbrains.stoneforge.routing.RangeRouter
import com.dashbrains.stoneforge.storage.StorageEngine
import com.dashbrains.stoneforge.transport.InternalTransport

// Named (not anonymous) placeholder objects: an anonymous `object : X {}` has no
// KClass.simpleName in Kotlin, which would print "null" in the wiring log line below
// instead of a meaningful component name.
private object PlaceholderClientApi : ClientApi
private object PlaceholderAdminPlane : AdminPlane
private object PlaceholderRangeRouter : RangeRouter
private object PlaceholderRangeReplica : RangeReplica
private object PlaceholderConsensusAdapter : ConsensusAdapter
private object PlaceholderStorageEngine : StorageEngine
private object PlaceholderInternalTransport : InternalTransport

/**
 * Composes the seven ADR-0001 modules into a single process, per this task's
 * acceptance criterion that a single process "wires the seven modules together per
 * T0001-01's boundaries." standalone-node is the composition root: unlike client-api
 * or any individual module (each of which is deliberately restricted to a subset of
 * the graph), it is the one place allowed to hold a reference to all seven, per ADR
 * 0001's "a production node may initially host the client API, administration plane,
 * router, internal transport, and many range replicas in one executable."
 *
 * Every instance held here is a placeholder — an anonymous implementation of that
 * module's still-empty T0001-01 marker interface — not real behavior, because there
 * isn't any yet. Real construction (a real router, a real replica per range, a real
 * consensus adapter and storage engine wired underneath it, real transport/admin
 * listeners) lands with T0002 onward as each module gains a real implementation behind
 * its marker interface; this class is where those later tasks replace these
 * placeholders, not a new composition mechanism they need to invent.
 */
class NodeComponents private constructor(
    val clientApi: ClientApi,
    val adminPlane: AdminPlane,
    val router: RangeRouter,
    val replica: RangeReplica,
    val consensusAdapter: ConsensusAdapter,
    val storageEngine: StorageEngine,
    val internalTransport: InternalTransport,
) {
    companion object {
        fun wire(): NodeComponents = NodeComponents(
            clientApi = PlaceholderClientApi,
            adminPlane = PlaceholderAdminPlane,
            router = PlaceholderRangeRouter,
            replica = PlaceholderRangeReplica,
            consensusAdapter = PlaceholderConsensusAdapter,
            storageEngine = PlaceholderStorageEngine,
            internalTransport = PlaceholderInternalTransport,
        )
    }
}
