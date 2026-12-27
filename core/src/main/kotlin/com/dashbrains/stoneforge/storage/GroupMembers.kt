package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.raft.proto.MembersRecord
import org.rocksdb.ReadOptions
import org.rocksdb.WriteBatch
import java.net.InetSocketAddress

private val FIRST_MEMBERS_NAME = "first_members".encodeToByteArray()

/**
 * Who keeps a range. Those that do not vote are learners, which only receive the log. The [addresses] hold
 * every member, with `null` if its address is unknown. Two lists with the same IDs are equal, whatever
 * addresses they know.
 */
internal class GroupMembers(val addresses: Map<String, InetSocketAddress?>, val voting: Set<String>) {

    constructor(all: Set<String>, voting: Set<String>) : this(all.associateWith { null }, voting)

    val all: Set<String> get() = addresses.keys

    override fun equals(other: Any?): Boolean = other is GroupMembers && other.all == all && other.voting == voting

    override fun hashCode(): Int = 31 * all.hashCode() + voting.hashCode()

    override fun toString(): String = "$all, voting $voting"

    fun toRecord(): MembersRecord = MembersRecord.newBuilder()
        .addAllMembers(all)
        .addAllVotingMembers(voting)
        .addAllAddresses(addresses.values.map { if (it == null) "" else "${it.hostString}:${it.port}" })
        .build()

    companion object {
        fun of(record: MembersRecord): GroupMembers {
            val addresses = record.membersList.withIndex().associate { (position, id) -> id to record.addressesList.getOrNull(position)?.let(::parseAddress) }

            return GroupMembers(addresses, record.votingMembersList.toSet())
        }

        /** Returns everyone who is in one of the [lists], with an address if one of them has it. */
        fun unionOf(lists: Iterable<GroupMembers>): GroupMembers {
            val addresses = mutableMapOf<String, InetSocketAddress?>()
            val voting = mutableSetOf<String>()

            for (list in lists) {
                for ((id, address) in list.addresses) if (addresses[id] == null) addresses[id] = address
                voting += list.voting
            }

            return GroupMembers(addresses, voting)
        }

        /**
         * Returns who kept [range] when a split created it, or `null` for the nodes that created the
         * cluster. The log of the range never says it, so all nodes have to store the same.
         */
        fun readFirst(database: NodeDatabase, range: KeyRange, options: ReadOptions): GroupMembers? =
            database.rocks.get(database.metadata, options, range.storageKey(FIRST_MEMBERS_NAME))?.let { of(MembersRecord.parseFrom(it)) }

        fun putFirst(batch: WriteBatch, database: NodeDatabase, range: KeyRange, members: GroupMembers) =
            batch.put(database.metadata, range.storageKey(FIRST_MEMBERS_NAME), members.toRecord().toByteArray())

        private fun parseAddress(text: String): InetSocketAddress? =
            if (text.isEmpty()) null else InetSocketAddress.createUnresolved(text.substringBeforeLast(':'), text.substringAfterLast(':').toInt())
    }
}
