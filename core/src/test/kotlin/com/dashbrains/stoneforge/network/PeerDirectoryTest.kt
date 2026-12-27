package com.dashbrains.stoneforge.network

import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PeerDirectoryTest {
    @Test
    fun `resolves settings before range addresses and range addresses before contacts`() {
        val configured = address(7100)
        val logged = address(7200)
        val contact = address(7300)
        val addresses = PeerDirectory(
            settings = mapOf("fixed" to configured, "removed" to configured),
            contacts = mapOf("fixed" to contact, "moved" to contact, "fallback" to contact, "removed" to contact),
            members = { mapOf("fixed" to logged, "moved" to logged, "fallback" to null, "missing" to null) },
            useContacts = { false },
        )

        assertEquals(configured, addresses.reachableAddress("fixed"))
        assertEquals(logged, addresses.reachableAddress("moved"))
        assertEquals(contact, addresses.reachableAddress("fallback"))
        assertNull(addresses.reachableAddress("missing"))
        assertNull(addresses.reachableAddress("removed"))
    }

    @Test
    fun `bootstrap contacts take over until the joining node receives data`() {
        val contact = address(7200)
        var hasData = false
        var members = mapOf("founder" to address(7100))
        val directory = PeerDirectory(emptyMap(), mapOf("later" to contact), { members }) { !hasData }

        assertEquals(setOf("later"), directory.membersForTraffic())
        assertEquals(contact, directory.reachableAddress("later"))
        assertNull(directory.reachableAddress("founder"))

        members = mapOf("next" to address(7300))
        hasData = true
        assertEquals(setOf("next"), directory.membersForTraffic())
        assertNull(directory.reachableAddress("later"))
    }

    @Test
    fun `accepts a stranger that a member describes, until the ranges say who belongs to them`() {
        val new = address(7400)
        var members = mapOf("n1" to address(7100))
        val directory = PeerDirectory(emptyMap(), emptyMap(), { members }) { false }

        directory.noteStranger("new")
        val asked = directory.takeStrangers()
        assertEquals(setOf("new"), asked)
        assertEquals(emptySet(), directory.takeStrangers())
        directory.introduce(asked, mapOf("n1" to address(7100), "new" to new, "removed" to address(7500)))
        assertEquals(setOf("n1", "new"), directory.membersForTraffic())
        assertEquals(new, directory.reachableAddress("new"))
        assertEquals(setOf("n1"), directory.currentMembers().keys, "others are told only what the ranges say")

        members = mapOf("n1" to address(7100), "new" to new)
        directory.reachableMembers()
        members = mapOf("n1" to address(7100))
        assertEquals(setOf("n1"), directory.membersForTraffic(), "the ranges have dropped it since")
    }

    private fun address(port: Int) = InetSocketAddress.createUnresolved("localhost", port)
}
