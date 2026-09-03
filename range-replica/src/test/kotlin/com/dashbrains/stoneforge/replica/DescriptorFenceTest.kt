package com.dashbrains.stoneforge.replica

import com.dashbrains.stoneforge.storage.ByteKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DescriptorFenceTest {

    private val current = RangeDescriptor(
        rangeId = 42uL,
        namespace = ByteKey.of("meta".toByteArray()),
        startKey = ByteKey.of("a".toByteArray()),
        endKey = ByteKey.of("z".toByteArray()),
        generation = 5uL,
        routingEpoch = 10uL,
        replicas = emptyList(),
        leaderReplicaId = 1uL,
        restoreEpoch = 1uL,
        raftConfigurationId = ByteKey.of("config".toByteArray()),
        phase = DescriptorPhase.FINAL,
        transitionId = ByteKey.EMPTY,
    )

    @Test
    fun `accepts a matching range id and generation with an older routing epoch`() {
        val request = RequestFence(rangeId = 42uL, generation = 5uL, routingEpoch = 3uL)
        assertEquals(FenceDecision.Accepted, DescriptorFence.evaluate(current, request))
    }

    @Test
    fun `accepts a matching range id and generation with the current routing epoch`() {
        val request = RequestFence(rangeId = 42uL, generation = 5uL, routingEpoch = 10uL)
        assertEquals(FenceDecision.Accepted, DescriptorFence.evaluate(current, request))
    }

    @Test
    fun `rejects a stale generation and discloses the current descriptor`() {
        val request = RequestFence(rangeId = 42uL, generation = 4uL, routingEpoch = 10uL)
        val decision = DescriptorFence.evaluate(current, request)
        check(decision is FenceDecision.Rejected)
        assertEquals(RejectReason.STALE_GENERATION, decision.reason)
        assertEquals(current, decision.currentDescriptor)
    }

    @Test
    fun `rejects a mismatched range id regardless of epoch or generation, without disclosing this descriptor`() {
        val request = RequestFence(rangeId = 999uL, generation = 5uL, routingEpoch = 10uL)
        val decision = DescriptorFence.evaluate(current, request)
        check(decision is FenceDecision.Rejected)
        assertEquals(RejectReason.WRONG_RANGE_ID, decision.reason)
        assertNull(decision.currentDescriptor)
    }

    @Test
    fun `wrong range id is rejected even with a matching generation and epoch`() {
        val request = RequestFence(rangeId = 999uL, generation = 5uL, routingEpoch = 10uL)
        val decision = DescriptorFence.evaluate(current, request)
        check(decision is FenceDecision.Rejected)
        assertEquals(RejectReason.WRONG_RANGE_ID, decision.reason)
    }
}
