package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.network.proto.SendResponse.Refusal
import kotlin.test.Test
import kotlin.test.assertEquals

class PeerRefusalsTest {
    @Test
    fun `one voter cannot stop a node even if it is the only known voter`() {
        var stops = 0
        val refusals = PeerRefusals({ setOf("n1") }) { stops++ }

        refusals.record("n1", Refusal.REMOVED)
        refusals.record("n1", Refusal.OTHER_INSTANCE)

        assertEquals(0, stops)
    }

    @Test
    fun `founders that have never met a joining node do not vote to stop it`() {
        var stops = 0
        val founders = setOf("n1", "n2", "n3")
        val refusals = PeerRefusals({ founders }) { stops++ }
        val standing = peerStanding("new", instanceId = 33, members = founders, founders = founders, knownInstance = null)
        assertEquals(Refusal.UNKNOWN, standing)

        founders.forEach { refusals.record(it, standing) }
        assertEquals(0, stops)
    }

    @Test
    fun `a learner does not count and an acceptance withdraws a refusal`() {
        var stops = 0
        val refusals = PeerRefusals({ setOf("n1", "n2", "n3") }) { stops++ }

        refusals.record("n1", Refusal.REMOVED)
        refusals.record("learner", Refusal.REMOVED)
        assertEquals(0, stops)

        refusals.record("n1", Refusal.NONE)
        refusals.record("n2", Refusal.OTHER_INSTANCE)
        assertEquals(0, stops)

        refusals.record("n3", Refusal.REMOVED)
        refusals.record("n1", Refusal.REMOVED)
        assertEquals(1, stops)
    }
}
