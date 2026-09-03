package com.dashbrains.stoneforge.replica

import com.dashbrains.stoneforge.storage.ByteKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SystemRangeBootstrapTest {

    private fun config() = SystemRangeBootstrapConfig(
        initialReplicas = listOf(
            ReplicaDescriptor(nodeId = 1uL, replicaId = 100uL, address = "10.0.0.1:9000", role = ReplicaRole.VOTER, serving = true, locallyFenced = false),
            ReplicaDescriptor(nodeId = 2uL, replicaId = 101uL, address = "10.0.0.2:9000", role = ReplicaRole.VOTER, serving = true, locallyFenced = false),
            ReplicaDescriptor(nodeId = 3uL, replicaId = 102uL, address = "10.0.0.3:9000", role = ReplicaRole.VOTER, serving = true, locallyFenced = false),
        ),
        raftConfigurationId = ByteKey.of("genesis".toByteArray()),
    )

    @Test
    fun `builds a single system-range descriptor from static configuration`() {
        val descriptor = SystemRangeBootstrap.descriptor(config())
        assertEquals(SYSTEM_RANGE_ID, descriptor.rangeId)
        assertEquals(SYSTEM_NAMESPACE, descriptor.namespace)
        assertNull(descriptor.endKey, "the system range covers its whole namespace unbounded")
        assertEquals(3, descriptor.replicas.size)
        assertEquals(100uL, descriptor.leaderReplicaId)
    }

    @Test
    fun `the system namespace is fixed, not caller-suppliable`() {
        // SystemRangeBootstrapConfig has no namespace field at all -- this test exists
        // to document that the namespace always comes from SYSTEM_NAMESPACE regardless
        // of what any two different configs otherwise specify.
        val first = SystemRangeBootstrap.descriptor(config())
        val second = SystemRangeBootstrap.descriptor(config().copy(raftConfigurationId = ByteKey.of("other".toByteArray())))
        assertEquals(first.namespace, second.namespace)
        assertEquals(SYSTEM_NAMESPACE, first.namespace)
    }

    @Test
    fun `the system range id is reserved and distinguishable via isSystemRange and requireUserRangeId`() {
        assertEquals(0uL, SYSTEM_RANGE_ID)
        val systemDescriptor = SystemRangeBootstrap.descriptor(config())
        assertTrue(isSystemRange(systemDescriptor))

        val userDescriptor = systemDescriptor.copy(rangeId = 1uL)
        assertFalse(isSystemRange(userDescriptor))
        requireUserRangeId(1uL) // must not throw
        assertFailsWith<IllegalArgumentException> { requireUserRangeId(SYSTEM_RANGE_ID) }
    }

    @Test
    fun `rejects bootstrap configuration with no initial replicas`() {
        val emptyConfig = config().copy(initialReplicas = emptyList())
        assertFailsWith<IllegalArgumentException> { SystemRangeBootstrap.descriptor(emptyConfig) }
    }
}
