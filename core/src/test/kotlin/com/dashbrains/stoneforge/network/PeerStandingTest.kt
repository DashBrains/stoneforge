package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.network.proto.SendResponse.Refusal
import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.NodeState
import kotlin.test.Test
import kotlin.test.assertEquals

class PeerStandingTest {

    private val active = ClusterNode("n2", address = null, instanceId = 19)

    @Test
    fun `a node with a record can send`() {
        assertEquals(Refusal.NONE, peerStanding(19, active, firstMet = null))
    }

    @Test
    fun `a founder without a record can send as the instance that was met first`() {
        assertEquals(Refusal.NONE, peerStanding(19, record = null, firstMet = 19))
        assertEquals(Refusal.OTHER_INSTANCE, peerStanding(20, record = null, firstMet = 19))
    }

    /** Someone can ask for its removal before it has registered. */
    @Test
    fun `a founder that leaves before it registered can still send`() {
        val leaving = active.copy(instanceId = 0, state = NodeState.LEAVING)
        assertEquals(Refusal.NONE, peerStanding(19, leaving, firstMet = 19))
        assertEquals(Refusal.OTHER_INSTANCE, peerStanding(20, leaving, firstMet = 19))
        assertEquals(Refusal.REMOVED, peerStanding(19, leaving.copy(state = NodeState.REMOVED), firstMet = 19))
    }

    @Test
    fun `nobody else can send without a record`() {
        assertEquals(Refusal.UNKNOWN, peerStanding(19, record = null, firstMet = null))
    }

    @Test
    fun `a wiped node has another instance even under the same ID`() {
        assertEquals(Refusal.OTHER_INSTANCE, peerStanding(20, active, firstMet = null))
    }

    /** An instance that was met before the registration can be the one that then got lost. */
    @Test
    fun `the record counts and not the instance that was met first`() {
        assertEquals(Refusal.NONE, peerStanding(19, active, firstMet = 20))
        assertEquals(Refusal.OTHER_INSTANCE, peerStanding(20, active, firstMet = 20))
    }

    @Test
    fun `a removed node cannot send, whatever its data directory is`() {
        for (instance in listOf(19L, 20L)) assertEquals(Refusal.REMOVED, peerStanding(instance, active.copy(state = NodeState.REMOVED), firstMet = 19))
    }
}
