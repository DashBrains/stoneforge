package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.history.RangeModel
import com.dashbrains.stoneforge.history.Request
import com.dashbrains.stoneforge.storage.AppliedState
import com.dashbrains.stoneforge.storage.KeyRange

/**
 * Checks that all nodes hold the same data of a range after the same entry of its log, whether they
 * applied the log or fetched the data. Clients cannot see such a difference until the wrong node leads.
 */
internal class ReplicaAgreement(splitKeys: List<Bytes>) {

    private val model = RangeModel(splitKeys)
    private val dataAt = KeyRange.cutAt(splitKeys).associateWith { mutableMapOf<Long, List<Entry>>() }

    fun check(node: SimulatedCluster.Node) {
        for ((range, known) in dataAt) {
            val replica = node.replicas[range.id]
            val index = replica.appliedIndex
            if (index == node.lastCheckedIndexes[range] || !replica.isRunning) continue
            node.lastCheckedIndexes[range] = index

            val data = AppliedState(node.database, range).scan(Scan(range.start, end = null, limit = 1_000)).entries
            val expected = known.getOrPut(index) { data }
            if (data != expected) throw AssertionError("${node.id} holds $data in range ${range.id} after entry $index, another node held $expected")
        }
    }

    /** Whether some node held data that gives this answer. Clients cannot tell how old the data was. */
    fun explains(request: Request, response: Any?): Boolean = when (request) {
        is Request.Get -> statesWith(request.key).any { data -> data.firstOrNull { it.key == request.key }?.value == response }
        is Request.ReadPage -> statesWith(request.scan.start).any { data -> model.page(data, request.scan) == response }
        is Request.Apply -> error("a write reads nothing")
    }

    /** Everything that some node held in the range of [key]. */
    private fun statesWith(key: Bytes): Collection<List<Entry>> = dataAt.entries.single { (range, _) -> key in range }.value.values
}
