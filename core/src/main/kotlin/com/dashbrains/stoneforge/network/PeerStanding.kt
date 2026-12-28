package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.network.proto.SendResponse.Refusal
import com.dashbrains.stoneforge.storage.ClusterNode

/**
 * Judges a sender by its [record] in the list of nodes. The [firstMet] instance counts only without a record,
 * and only a founder can have one then.
 */
internal fun peerStanding(instanceId: Long, record: ClusterNode?, firstMet: Long?): Refusal = when {
    record != null && record.isRemoved -> Refusal.REMOVED
    record == null && firstMet == null -> Refusal.UNKNOWN
    instanceId != (record?.instanceId ?: firstMet) -> Refusal.OTHER_INSTANCE
    else -> Refusal.NONE
}
