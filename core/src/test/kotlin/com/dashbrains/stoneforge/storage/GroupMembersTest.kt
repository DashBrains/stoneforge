package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.raft.proto.MembersRecord
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class GroupMembersTest {

    @Test
    fun `a record keeps the members and who of them votes`() {
        val members = GroupMembers.first(setOf("n1", "n2", "n4"), voting = setOf("n1", "n2"))

        assertEquals(members, GroupMembers.of(MembersRecord.parseFrom(members.toRecord().toByteArray())))
    }

    @Test
    fun `two lists differ if someone votes in only one of them`() {
        val members = GroupMembers.first(setOf("n1", "n2"), voting = setOf("n1"))

        assertNotEquals(GroupMembers.first(setOf("n1", "n2"), voting = setOf("n1", "n2")), members)
        assertNotEquals(GroupMembers.first(setOf("n1"), voting = setOf("n1")), members)
    }
}
