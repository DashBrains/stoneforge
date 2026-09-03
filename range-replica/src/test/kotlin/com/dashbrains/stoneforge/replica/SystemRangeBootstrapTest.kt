package com.dashbrains.stoneforge.replica

import com.dashbrains.stoneforge.storage.ByteKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class SystemRangeBootstrapTest {

    private fun config() = SystemRangeBootstrapConfig(
        namespace = ByteKey.of("system".toByteArray()),
        initialReplicas = listOf(
            ReplicaDescriptor(nodeId = 1uL, replicaId = 100uL, serving = true, locallyFenced = false),
            ReplicaDescriptor(nodeId = 2uL, replicaId = 101uL, serving = true, locallyFenced = false),
            ReplicaDescriptor(nodeId = 3uL, replicaId = 102uL, serving = true, locallyFenced = false),
        ),
        raftConfigurationId = ByteKey.of("genesis".toByteArray()),
    )

    @Test
    fun `builds a single system-range descriptor from static configuration`() {
        val descriptor = SystemRangeBootstrap.descriptor(config())
        assertEquals(SYSTEM_RANGE_ID, descriptor.rangeId)
        assertEquals(ByteKey.of("system".toByteArray()), descriptor.namespace)
        assertNull(descriptor.endKey, "the system range covers its whole namespace unbounded")
        assertEquals(3, descriptor.replicas.size)
        assertEquals(100uL, descriptor.leaderReplicaId)
    }

    @Test
    fun `the system range id is reserved and distinguishable from any user range`() {
        assertEquals(0uL, SYSTEM_RANGE_ID)
        val userRange = SystemRangeBootstrap.descriptor(config()).copy(rangeId = 1uL)
        assert(userRange.rangeId != SYSTEM_RANGE_ID)
    }

    @Test
    fun `rejects bootstrap configuration with no initial replicas`() {
        val emptyConfig = config().copy(initialReplicas = emptyList())
        assertFailsWith<IllegalArgumentException> { SystemRangeBootstrap.descriptor(emptyConfig) }
    }
}
