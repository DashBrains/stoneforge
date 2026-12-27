package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.network.proto.SendResponse.Refusal
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals

class PeerRefusalsTest {

    private var stops = 0
    private val refusals = PeerRefusals { stops++ }
    private val founders = voters("n1", "n2", "n3")

    @Test
    fun `one node cannot stop another even if it is the only voter`() {
        refusals.record("n1", Refusal.REMOVED, voters("n1"))
        refusals.record("n1", Refusal.OTHER_INSTANCE, voters("n1"))

        assertEquals(0, stops)
    }

    @Test
    fun `founders that have never met a joining node do not vote to stop it`() {
        val standing = peerStanding("new", instanceId = 33, members = founders.keys, founders = founders.keys, knownInstance = null)
        assertEquals(Refusal.UNKNOWN, standing)

        founders.keys.forEach { refusals.record(it, standing, founders) }

        assertEquals(0, stops)
        assertEquals(emptyMap(), refusals.judges())
    }

    @Test
    fun `a node that does not vote does not count and an acceptance withdraws a refusal`() {
        refusals.record("n1", Refusal.REMOVED, founders)
        refusals.record("learner", Refusal.REMOVED, founders)
        assertEquals(0, stops)

        refusals.record("n1", Refusal.NONE, emptyMap())
        refusals.record("n2", Refusal.OTHER_INSTANCE, founders)
        assertEquals(0, stops)

        refusals.record("n3", Refusal.REMOVED, founders)
        refusals.record("n1", Refusal.REMOVED, founders)
        assertEquals(1, stops)
    }

    /** The node knows only the founders, and one of them is left. */
    @Test
    fun `the voters that replaced others since can decide as well`() {
        val current = voters("n2", "n4", "n5")

        refusals.record("n2", Refusal.REMOVED, current)
        assertEquals(0, stops)
        assertEquals(current, refusals.judges())

        refusals.record("n4", Refusal.REMOVED, current)
        assertEquals(1, stops)
    }

    @Test
    fun `the judges are forgotten once nobody refuses the node`() {
        refusals.record("n2", Refusal.REMOVED, founders)
        refusals.record("n2", Refusal.NONE, emptyMap())

        assertEquals(emptyMap(), refusals.judges())
    }

    private fun voters(vararg ids: String): Map<String, InetSocketAddress?> = ids.associateWith { InetSocketAddress.createUnresolved(it, 7100) }
}
