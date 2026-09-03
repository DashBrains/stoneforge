package com.dashbrains.stoneforge.replica

import com.dashbrains.stoneforge.storage.ByteKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RangeDescriptorTest {

    private fun sampleDescriptor(endKey: ByteKey?, generation: ULong = 1uL) = RangeDescriptor(
        rangeId = 42uL,
        namespace = ByteKey.of("meta".toByteArray()),
        startKey = ByteKey.of("a".toByteArray()),
        endKey = endKey,
        generation = generation,
        routingEpoch = 7uL,
        replicas = listOf(
            ReplicaDescriptor(nodeId = 1uL, replicaId = 10uL, serving = true, locallyFenced = false),
            ReplicaDescriptor(nodeId = 2uL, replicaId = 11uL, serving = false, locallyFenced = true),
        ),
        leaderReplicaId = 10uL,
        restoreEpoch = 3uL,
        raftConfigurationId = ByteKey.of("config-1".toByteArray()),
        phase = DescriptorPhase.FINAL,
        transitionId = ByteKey.of("txn-1".toByteArray()),
    )

    @Test
    fun `round-trips a bounded descriptor losslessly`() {
        val original = sampleDescriptor(endKey = ByteKey.of("z".toByteArray()))
        val decoded = RangeDescriptorCodec.decode(RangeDescriptorCodec.encode(original))
        assertEquals(original, decoded)
    }

    @Test
    fun `round-trips the unbounded-end case losslessly`() {
        val original = sampleDescriptor(endKey = null)
        val decoded = RangeDescriptorCodec.decode(RangeDescriptorCodec.encode(original))
        assertEquals(original, decoded)
        assertEquals(null, decoded.endKey)
    }

    @Test
    fun `requireValidSuccessor accepts a strictly greater generation on the same range`() {
        val previous = sampleDescriptor(endKey = null, generation = 1uL)
        val next = sampleDescriptor(endKey = null, generation = 2uL)
        RangeDescriptor.requireValidSuccessor(previous, next) // must not throw
    }

    @Test
    fun `requireValidSuccessor rejects a non-increasing generation`() {
        val previous = sampleDescriptor(endKey = null, generation = 5uL)
        val sameGeneration = sampleDescriptor(endKey = null, generation = 5uL)
        val lowerGeneration = sampleDescriptor(endKey = null, generation = 4uL)

        assertFailsWith<IllegalArgumentException> { RangeDescriptor.requireValidSuccessor(previous, sameGeneration) }
        assertFailsWith<IllegalArgumentException> { RangeDescriptor.requireValidSuccessor(previous, lowerGeneration) }
    }

    @Test
    fun `requireValidSuccessor rejects a change in range_id`() {
        val previous = sampleDescriptor(endKey = null, generation = 1uL)
        val differentRange = previous.copy(rangeId = 99uL, generation = 2uL)
        assertFailsWith<IllegalArgumentException> { RangeDescriptor.requireValidSuccessor(previous, differentRange) }
    }
}
