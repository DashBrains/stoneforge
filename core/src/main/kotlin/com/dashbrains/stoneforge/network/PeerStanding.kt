package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.network.proto.SendResponse.Refusal

/** The caller includes bootstrap contacts in [members] only while the node has received no data. */
internal fun peerStanding(
    sender: String,
    instanceId: Long,
    members: Set<String>,
    founders: Set<String>,
    knownInstance: Long?,
): Refusal = when {
    sender in members && (knownInstance == null || knownInstance == instanceId) -> Refusal.NONE
    sender in members -> Refusal.OTHER_INSTANCE
    sender in founders || knownInstance != null -> Refusal.REMOVED
    else -> Refusal.UNKNOWN
}
