package com.dashbrains.stoneforge.storage

import com.dashbrains.stoneforge.raft.ReplicaId
import com.dashbrains.stoneforge.raft.proto.MembersRecord
import org.rocksdb.ReadOptions
import org.rocksdb.WriteBatch

private val FIRST_MEMBERS_NAME = "first_members".encodeToByteArray()

/** Who keeps a range. Those of [all] that do not vote are learners, which only receive the log. */
internal data class GroupMembers(val all: Set<ReplicaId>, val voting: Set<ReplicaId>) {

    val nodeIds: Set<String> get() = all.mapTo(linkedSetOf(), ReplicaId::nodeId)

    val votingNodeIds: Set<String> get() = voting.mapTo(linkedSetOf(), ReplicaId::nodeId)

    /** Returns the member on this node. There is at most one. */
    fun replicaOf(nodeId: String): ReplicaId? = all.find { it.nodeId == nodeId }

    /** Who keeps a range that a split cuts off this one. The log of the new range starts anew, and so do the numbers. */
    fun afterSplit(): GroupMembers = first(nodeIds, votingNodeIds)

    override fun toString(): String = "$all, voting $voting"

    fun toRecord(): MembersRecord =
        MembersRecord.newBuilder().addAllReplicas(all.map { it.toRecord(isVoting = it in voting) }).build()

    companion object {
        fun of(record: MembersRecord): GroupMembers {
            val (voting, learning) = record.replicasList.partition { it.isVoting }
            val voters = voting.mapTo(linkedSetOf(), ReplicaId::of)

            return GroupMembers(voters + learning.map(ReplicaId::of), voters)
        }

        /** The members that a range starts with. */
        fun first(nodeIds: Set<String>, voting: Set<String> = nodeIds) =
            GroupMembers(nodeIds.mapTo(linkedSetOf()) { ReplicaId(it, 0) }, voting.mapTo(linkedSetOf()) { ReplicaId(it, 0) })

        /**
         * Returns who kept [range] when a split created it, or `null` for the nodes that created the
         * cluster. The log of the range never says it, so all nodes have to store the same.
         */
        fun readFirst(database: NodeDatabase, range: KeyRange, options: ReadOptions): GroupMembers? =
            database.rocks.get(database.metadata, options, range.storageKey(FIRST_MEMBERS_NAME))?.let { of(MembersRecord.parseFrom(it)) }

        fun putFirst(batch: WriteBatch, database: NodeDatabase, range: KeyRange, members: GroupMembers) =
            batch.put(database.metadata, range.storageKey(FIRST_MEMBERS_NAME), members.toRecord().toByteArray())

        fun deleteFirst(batch: WriteBatch, database: NodeDatabase, range: KeyRange) =
            batch.delete(database.metadata, range.storageKey(FIRST_MEMBERS_NAME))
    }
}
