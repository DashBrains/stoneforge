package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.network.proto.SendResponse.Refusal
import kotlin.test.Test
import kotlin.test.assertEquals

class PeerStandingTest {
    private val founders = setOf("n1", "n2", "n3")

    @Test
    fun `a known member and an unmet member can send`() {
        assertEquals(Refusal.NONE, standing("n2", founders, known = 19))
        assertEquals(Refusal.NONE, standing("n2", founders, known = null))
    }

    @Test
    fun `a node that lags does not recognize a new member yet`() {
        assertEquals(Refusal.UNKNOWN, standing("recent", founders, known = null))
    }

    @Test
    fun `a former founder and a member met after founding are removed`() {
        val current = setOf("n1", "n2", "n4")
        assertEquals(Refusal.REMOVED, standing("n3", current, known = null))
        assertEquals(Refusal.REMOVED, standing("past", current, known = 19))
    }

    @Test
    fun `a wiped member has another instance even under the same ID`() {
        assertEquals(Refusal.OTHER_INSTANCE, standing("n3", founders, known = 44))
    }

    @Test
    fun `a node replaced in one range remains a member while another range has it`() {
        val firstRange = setOf("n1", "n2", "n4")
        val secondRange = founders

        assertEquals(Refusal.NONE, standing("n3", firstRange + secondRange, known = 19))
    }

    @Test
    fun `a new node can hear from a leader in its contacts who was not a founder`() {
        val bootstrapContacts = setOf("n1", "n2", "newLeader")

        assertEquals(Refusal.NONE, standing("newLeader", bootstrapContacts, known = null))
        assertEquals(Refusal.REMOVED, standing("n3", bootstrapContacts, known = null))
    }

    private fun standing(sender: String, members: Set<String>, known: Long?): Refusal =
        peerStanding(sender, instanceId = 19, members = members, founders = founders, knownInstance = known)
}
