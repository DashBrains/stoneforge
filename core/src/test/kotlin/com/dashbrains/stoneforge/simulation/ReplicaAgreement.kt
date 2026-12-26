package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.ScanPage
import com.dashbrains.stoneforge.history.Request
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

    /** Whether some node held data that gives this answer. Clients cannot tell how old the data was. */
    fun explains(request: Request, response: Any?): Boolean = dataAt.values.any { data ->
        when (request) {
            is Request.Get -> data.firstOrNull { it.key == request.key }?.value == response
            is Request.ReadPage -> {
                val inRange = data.filter { it.key >= request.scan.start && (request.scan.end == null || it.key < checkNotNull(request.scan.end)) }
                ScanPage(inRange.take(request.scan.limit), inRange.getOrNull(request.scan.limit)?.key) == response
            }
            is Request.Apply -> error("a write reads nothing")
        }
    }
}
