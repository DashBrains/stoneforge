package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.raft.proto.MembersRecord
import org.rocksdb.ReadOptions
import org.rocksdb.WriteBatch

private val FIRST_MEMBERS_NAME = "first_members".encodeToByteArray()

/** Who keeps a range. Those of [all] that do not vote are learners, which only receive the log. */
internal data class GroupMembers(val all: Set<String>, val voting: Set<String>) {

    override fun toString(): String = "$all, voting $voting"

    fun toRecord(): MembersRecord = MembersRecord.newBuilder().addAllMembers(all).addAllVotingMembers(voting).build()

    companion object {
        fun of(record: MembersRecord) = GroupMembers(record.membersList.toSet(), record.votingMembersList.toSet())

        /**
         * Returns who kept [range] when a split created it, or `null` for the nodes that created the
         * cluster. The log of the range never says it, so all nodes have to store the same.
         */
        fun readFirst(database: NodeDatabase, range: KeyRange, options: ReadOptions): GroupMembers? =
            database.rocks.get(database.metadata, options, range.storageKey(FIRST_MEMBERS_NAME))?.let { of(MembersRecord.parseFrom(it)) }

        fun putFirst(batch: WriteBatch, database: NodeDatabase, range: KeyRange, members: GroupMembers) =
            batch.put(database.metadata, range.storageKey(FIRST_MEMBERS_NAME), members.toRecord().toByteArray())
    }
}
