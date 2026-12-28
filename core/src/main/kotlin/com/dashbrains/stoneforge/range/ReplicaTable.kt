package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.raft.Replica
import java.util.TreeMap

/** Finds a replica by a key or by the ID of its range. It never changes, so that any thread can use it. */
internal class ReplicaTable(val everything: List<Replica>) {

    val cluster = everything.find { it.range.isCluster }
    val replicas = everything.filterNot { it.range.isCluster }.sortedBy { it.range.start }

    private val byStart = replicas.associateByTo(TreeMap()) { it.range.start }
    private val byId = everything.associateBy { it.range.id }

    fun find(rangeId: Long): Replica? = byId[rangeId]

    fun holderOf(key: Bytes): Replica? = byStart.floorEntry(key)?.value?.takeIf { key in it.range }

    operator fun plus(added: List<Replica>) = ReplicaTable(everything + added)

    operator fun minus(removed: Replica) = ReplicaTable(everything - removed)
}
