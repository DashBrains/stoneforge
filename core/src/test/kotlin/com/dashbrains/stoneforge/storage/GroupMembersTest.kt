package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.raft.proto.MembersRecord
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class GroupMembersTest {

    private val named = InetSocketAddress.createUnresolved("n2.example", 7_000)
    private val ipv6 = InetSocketAddress.createUnresolved("::1", 7_001)

    @Test
    fun `a record keeps every address and every gap between them`() {
        val members = GroupMembers(mapOf("n1" to null, "n2" to named, "n3" to null, "n4" to ipv6), voting = setOf("n1", "n2"))

        val read = GroupMembers.of(MembersRecord.parseFrom(members.toRecord().toByteArray()))

        assertEquals(members, read)
        assertEquals(members.addresses, read.addresses)
    }

    @Test
    fun `a record from before there were addresses still names its members`() {
        val old = MembersRecord.newBuilder().addMembers("n1").addMembers("n2").addVotingMembers("n1").build()

        assertEquals(mapOf("n1" to null, "n2" to null), GroupMembers.of(old).addresses)
        assertEquals(setOf("n1"), GroupMembers.of(old).voting)
    }

    @Test
    fun `only the IDs count when two lists are compared`() {
        val members = GroupMembers(mapOf("n1" to null, "n2" to named), voting = setOf("n1"))

        assertEquals(GroupMembers(all = setOf("n1", "n2"), voting = setOf("n1")), members)
        assertNotEquals(GroupMembers(all = setOf("n1", "n2"), voting = setOf("n1", "n2")), members)
        assertNotEquals(GroupMembers(all = setOf("n1"), voting = setOf("n1")), members)
    }

    @Test
    fun `the union has an address if one of the lists has it`() {
        val union = GroupMembers.unionOf(
            listOf(
                GroupMembers(mapOf("n1" to null, "n2" to null), voting = setOf("n1", "n2")),
                GroupMembers(mapOf("n1" to null, "n2" to named), voting = setOf("n1")),
                GroupMembers(mapOf("n2" to null, "n4" to ipv6), voting = setOf("n2")),
            ),
        )

        assertEquals(mapOf("n1" to null, "n2" to named, "n4" to ipv6), union.addresses)
        assertEquals(setOf("n1", "n2"), union.voting)
    }
}
