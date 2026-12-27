package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.range.JoinedMembers
import com.dashbrains.stoneforge.storage.GroupMembers
import java.net.InetSocketAddress
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PeerDirectoryTest {

    private var members = mapOf<String, InetSocketAddress?>("n1" to address(7100), "n2" to address(7200))
    private var knowsAllMembers = true
    private var judges = emptyMap<String, InetSocketAddress?>()
    private var nanoTime = 0L

    @Test
    fun `resolves settings before range addresses and range addresses before contacts`() {
        val configured = address(7100)
        val logged = address(7200)
        val contact = address(7300)
        members = mapOf("fixed" to logged, "moved" to logged, "fallback" to null, "missing" to null)
        val addresses = directory(
            settings = mapOf("fixed" to configured, "removed" to configured),
            contacts = mapOf("fixed" to contact, "moved" to contact, "fallback" to contact, "removed" to contact),
        )

        assertEquals(configured, addresses.reachableAddress("fixed"))
        assertEquals(logged, addresses.reachableAddress("moved"))
        assertEquals(contact, addresses.reachableAddress("fallback"))
        assertNull(addresses.reachableAddress("missing"))
        assertNull(addresses.reachableAddress("removed"))
    }

    /** The log starts with the founders. If they were replaced since, following it would cut the node off from everyone. */
    @Test
    fun `a joining node relies on its contacts until every range contains it`() {
        val contact = address(7400)
        val directory = directory(contacts = mapOf("later" to contact))
        members = emptyMap()
        knowsAllMembers = false

        assertEquals(setOf("later"), directory.membersForTraffic())
        assertEquals(contact, directory.reachableAddress("later"))
        assertNull(directory.reachableAddress("n1"))

        members = mapOf("next" to address(7300), "new" to address(7500))
        assertEquals(setOf("later", "next", "new"), directory.membersForTraffic(), "another range may need the contact")

        knowsAllMembers = true
        assertEquals(setOf("next", "new"), directory.membersForTraffic())
        assertNull(directory.reachableAddress("later"))
    }

    @Test
    fun `accepts a stranger that a member describes, until the ranges say who belongs to them`() {
        val new = address(7400)
        val directory = directory()

        directory.noteStranger("new")
        val asked = directory.takeStrangers()
        assertEquals(setOf("new"), asked)
        assertEquals(emptySet(), directory.takeStrangers())
        directory.introduce("n1", asked, mapOf("n1" to address(7100), "new" to new, "other" to address(7500)))
        assertEquals(setOf("n1", "n2", "new"), directory.membersForTraffic())
        assertEquals(new, directory.reachableAddress("new"))
        assertEquals(setOf("n1", "n2"), directory.currentMembers().keys, "others are told only what the ranges say")

        val before = members
        members = before + ("new" to new)
        directory.reachableNodes()
        members = before
        assertEquals(setOf("n1", "n2"), directory.membersForTraffic(), "the ranges have dropped it since")
    }

    /** A node that lags can still list one that was removed, and the removed one lists itself. */
    @Test
    fun `an introduction ends unless others confirm it`() {
        val directory = directory()
        val described = mapOf("new" to address(7400))
        directory.introduce("n1", setOf("new"), described)

        nanoTime += TimeUnit.SECONDS.toNanos(50)
        assertEquals(setOf("new"), directory.introducedNodes())
        directory.introduce("n2", directory.introducedNodes(), described)
        nanoTime += TimeUnit.SECONDS.toNanos(50)
        assertEquals(setOf("n1", "n2", "new"), directory.reachableNodes().keys)

        directory.introduce("new", directory.introducedNodes(), described)
        nanoTime += TimeUnit.SECONDS.toNanos(11)
        assertEquals(setOf("n1", "n2"), directory.reachableNodes().keys)
        assertEquals(setOf("n1", "n2"), directory.membersForTraffic())
    }

    @Test
    fun `nobody can introduce a founder that the ranges have dropped`() {
        val directory = directory()

        directory.noteStranger("n3")

        assertEquals(emptySet(), directory.takeStrangers())
    }

    @Test
    fun `a node connects to its judges but does not listen to them`() {
        val directory = directory()
        judges = mapOf("n1" to address(9100), "n4" to address(7400))

        assertEquals(mapOf("n1" to address(7100), "n2" to address(7200), "n4" to address(7400)), directory.reachableNodes())
        assertEquals(setOf("n1", "n2"), directory.membersForTraffic())
    }

    private fun directory(
        settings: Map<String, InetSocketAddress> = emptyMap(),
        contacts: Map<String, InetSocketAddress?> = emptyMap(),
    ) = PeerDirectory(founders = setOf("n1", "n2", "n3"), settings, contacts, { JoinedMembers(GroupMembers(members, members.keys), knowsAllMembers) }, { judges }, { nanoTime })

    private fun address(port: Int) = InetSocketAddress.createUnresolved("localhost", port)
}
