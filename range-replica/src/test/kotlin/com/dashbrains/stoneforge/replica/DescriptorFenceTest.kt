package com.dashbrains.stoneforge.replica

import com.dashbrains.stoneforge.storage.ByteKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DescriptorFenceTest {

    private val namespace = ByteKey.of("meta".toByteArray())

    private val current = RangeDescriptor(
        rangeId = 42uL,
        namespace = namespace,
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

    private fun requestFor(
        rangeId: ULong = 42uL,
        generation: ULong = 5uL,
        routingEpoch: ULong = 10uL,
        namespace: ByteKey = this.namespace,
        key: ByteKey = ByteKey.of("m".toByteArray()),
    ) = RequestFence(rangeId, generation, routingEpoch, namespace, key)

    @Test
    fun `accepts a matching range id and generation, key in bounds, with an older routing epoch`() {
        assertEquals(FenceDecision.Accepted, DescriptorFence.evaluate(current, requestFor(routingEpoch = 3uL)))
    }

    @Test
    fun `accepts a matching range id and generation, key in bounds, with the current routing epoch`() {
        assertEquals(FenceDecision.Accepted, DescriptorFence.evaluate(current, requestFor(routingEpoch = 10uL)))
    }

    @Test
    fun `rejects a stale generation and discloses the current descriptor`() {
        val decision = DescriptorFence.evaluate(current, requestFor(generation = 4uL))
        check(decision is FenceDecision.Rejected)
        assertEquals(RejectReason.STALE_GENERATION, decision.reason)
        assertEquals(current, decision.currentDescriptor)
    }

    @Test
    fun `rejects a mismatched range id regardless of epoch or generation, without disclosing this descriptor`() {
        val decision = DescriptorFence.evaluate(current, requestFor(rangeId = 999uL))
        check(decision is FenceDecision.Rejected)
        assertEquals(RejectReason.WRONG_RANGE_ID, decision.reason)
        assertNull(decision.currentDescriptor)
    }

    @Test
    fun `wrong range id is rejected even with a matching generation and epoch`() {
        val decision = DescriptorFence.evaluate(current, requestFor(rangeId = 999uL, generation = 5uL, routingEpoch = 10uL))
        check(decision is FenceDecision.Rejected)
        assertEquals(RejectReason.WRONG_RANGE_ID, decision.reason)
    }

    @Test
    fun `rejects a key before start_key`() {
        val decision = DescriptorFence.evaluate(current, requestFor(key = ByteKey.of("0".toByteArray())))
        check(decision is FenceDecision.Rejected)
        assertEquals(RejectReason.KEY_OUT_OF_RANGE, decision.reason)
        assertEquals(current, decision.currentDescriptor)
    }

    @Test
    fun `rejects a key at or after end_key (exclusive bound)`() {
        val decision = DescriptorFence.evaluate(current, requestFor(key = ByteKey.of("z".toByteArray())))
        check(decision is FenceDecision.Rejected)
        assertEquals(RejectReason.KEY_OUT_OF_RANGE, decision.reason)
    }

    @Test
    fun `accepts start_key itself as inclusive`() {
        val decision = DescriptorFence.evaluate(current, requestFor(key = ByteKey.of("a".toByteArray())))
        assertEquals(FenceDecision.Accepted, decision)
    }

    @Test
    fun `rejects a key in the right numeric range but the wrong namespace`() {
        val decision = DescriptorFence.evaluate(current, requestFor(namespace = ByteKey.of("other".toByteArray())))
        check(decision is FenceDecision.Rejected)
        assertEquals(RejectReason.KEY_OUT_OF_RANGE, decision.reason)
    }

    @Test
    fun `accepts an in-range key when the descriptor's end is unbounded`() {
        val unbounded = current.copy(endKey = null)
        val decision = DescriptorFence.evaluate(unbounded, requestFor(key = ByteKey.of("zzzzzz".toByteArray())))
        assertEquals(FenceDecision.Accepted, decision)
    }
}
