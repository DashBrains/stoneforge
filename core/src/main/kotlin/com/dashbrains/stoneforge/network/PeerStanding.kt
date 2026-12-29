package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.network.proto.SendResponse.Refusal
import com.dashbrains.stoneforge.storage.ClusterNode

/**
 * Judges a sender by its [record] in the list of nodes. The [firstMet] instance counts only until the node has registered,
 * and only a founder can have one then.
 */
internal fun peerStanding(instanceId: Long, record: ClusterNode?, firstMet: Long?): Refusal {
    if (record?.isRemoved == true) return Refusal.REMOVED

    val expected = if (record == null || record.isUnregistered) firstMet else record.instanceId
    return when (expected) {
        null -> Refusal.UNKNOWN
        instanceId -> Refusal.NONE
        else -> Refusal.OTHER_INSTANCE
    }
}
