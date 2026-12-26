package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.storage.AppliedState

/**
 * Checks that all nodes hold the same data after the same log entry, whether they applied the
 * log or fetched the data. Clients cannot see such a difference until the wrong node leads.
 */
internal class ReplicaAgreement {

    private val dataAt = mutableMapOf<Long, List<Entry>>()

    fun check(node: SimulatedCluster.Node) {
        val index = node.replica.appliedIndex
        if (index == node.lastCheckedIndex || !node.replica.isRunning) return
        node.lastCheckedIndex = index

        val data = AppliedState(node.database).scan(Scan(Bytes.EMPTY, end = null, limit = 1_000)).entries
        val expected = dataAt.getOrPut(index) { data }
        if (data != expected) throw AssertionError("${node.id} holds $data after entry $index, another node held $expected")
    }
}
