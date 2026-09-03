package com.dashbrains.stoneforge.replica

import com.dashbrains.stoneforge.storage.ByteKey
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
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
            ReplicaDescriptor(nodeId = 1uL, replicaId = 10uL, address = "10.0.0.1:9000", role = ReplicaRole.VOTER, serving = true, locallyFenced = false),
            ReplicaDescriptor(nodeId = 2uL, replicaId = 11uL, address = "10.0.0.2:9000", role = ReplicaRole.LEARNER, serving = false, locallyFenced = true),
        ),
        leaderReplicaId = 10uL,
        restoreEpoch = 3uL,
        raftConfigurationId = ByteKey.of("config-1".toByteArray()),
        phase = DescriptorPhase.FINAL,
        transitionId = ByteKey.of("txn-1".toByteArray()),
    )

    @Test
    fun `round-trips a bounded descriptor losslessly, including replica address and role`() {
        val original = sampleDescriptor(endKey = ByteKey.of("z".toByteArray()))
        val decoded = RangeDescriptorCodec.decode(RangeDescriptorCodec.encode(original))
        assertEquals(original, decoded)
        assertEquals("10.0.0.1:9000", decoded.replicas[0].address)
        assertEquals(ReplicaRole.LEARNER, decoded.replicas[1].role)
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

    @Test
    fun `RangeDescriptorState only advances through a validated transition`() {
        val genesis = sampleDescriptor(endKey = null, generation = 1uL)
        val state = RangeDescriptorState.initial(genesis)
        assertEquals(genesis, state.current)

        val next = sampleDescriptor(endKey = null, generation = 2uL)
        state.advanceTo(next)
        assertEquals(next, state.current)
    }

    @Test
    fun `RangeDescriptorState rejects an invalid transition and keeps the prior descriptor current`() {
        val genesis = sampleDescriptor(endKey = null, generation = 5uL)
        val state = RangeDescriptorState.initial(genesis)

        val staleNext = sampleDescriptor(endKey = null, generation = 4uL)
        assertFailsWith<IllegalArgumentException> { state.advanceTo(staleNext) }
        assertEquals(genesis, state.current, "a rejected transition must not change the held descriptor")
    }

    @Test
    fun `decode rejects a truncated encoding`() {
        val encoded = RangeDescriptorCodec.encode(sampleDescriptor(endKey = ByteKey.of("z".toByteArray())))
        val truncated = encoded.copyOf(encoded.size - 5)
        assertFailsWith<Exception> { RangeDescriptorCodec.decode(truncated) }
    }

    @Test
    fun `decode rejects trailing bytes after a complete descriptor`() {
        val encoded = RangeDescriptorCodec.encode(sampleDescriptor(endKey = ByteKey.of("z".toByteArray())))
        val withTrailingGarbage = encoded + byteArrayOf(1, 2, 3)
        assertFailsWith<IllegalArgumentException> { RangeDescriptorCodec.decode(withTrailingGarbage) }
    }

    @Test
    fun `decode rejects a corrupted length prefix that claims more bytes than remain`() {
        val corrupted = rawEncoding {
            writeLong(1L) // rangeId
            writeInt(Int.MAX_VALUE) // corrupted namespace length prefix
            write(byteArrayOf(1, 2, 3)) // far fewer bytes are actually present
        }
        assertFailsWith<IllegalArgumentException> { RangeDescriptorCodec.decode(corrupted) }
    }

    @Test
    fun `decode rejects an out-of-range phase ordinal`() {
        val corrupted = rawEncoding {
            writeLong(1L) // rangeId
            writeLenPrefixed("ns".toByteArray()) // namespace
            writeLenPrefixed("a".toByteArray()) // startKey
            writeBoolean(false) // no endKey
            writeLong(1L) // generation
            writeLong(1L) // routingEpoch
            writeInt(0) // replicaCount
            writeLong(0L) // leaderReplicaId
            writeLong(1L) // restoreEpoch
            writeLenPrefixed("cfg".toByteArray()) // raftConfigurationId
            writeInt(99) // invalid phase ordinal
            writeLenPrefixed("txn".toByteArray()) // transitionId
        }
        assertFailsWith<IllegalArgumentException> { RangeDescriptorCodec.decode(corrupted) }
    }

    @Test
    fun `decode rejects a negative replica count`() {
        val corrupted = rawEncoding {
            writeLong(1L) // rangeId
            writeLenPrefixed("ns".toByteArray()) // namespace
            writeLenPrefixed("a".toByteArray()) // startKey
            writeBoolean(false) // no endKey
            writeLong(1L) // generation
            writeLong(1L) // routingEpoch
            writeInt(-1) // invalid replica count
        }
        assertFailsWith<IllegalArgumentException> { RangeDescriptorCodec.decode(corrupted) }
    }

    private fun rawEncoding(block: DataOutputStream.() -> Unit): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use(block)
        return out.toByteArray()
    }

    private fun DataOutputStream.writeLenPrefixed(bytes: ByteArray) {
        writeInt(bytes.size)
        write(bytes)
    }
}
