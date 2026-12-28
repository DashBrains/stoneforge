package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.Scan
import com.dashbrains.stoneforge.history.Request
import com.dashbrains.stoneforge.history.StoreModel
import com.dashbrains.stoneforge.storage.AppliedState
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.RangeList

/**
 * Checks that all nodes have the same limits and the same data of a range after the same entry of its
 * log, whether they applied the log or fetched the data. Clients cannot see such a difference until
 * the wrong node leads.
 */
internal class ReplicaAgreement {

    /** By the ID of a range, what it held after each entry. */
    private val statesOf = mutableMapOf<Long, MutableMap<Long, State>>()

    fun check(node: SimulatedNode) {
        for (replica in node.held) {
            val range = replica.range
            val index = replica.appliedIndex
            if (index == node.lastCheckedIndexes[range.id] || !replica.isRunning) continue
            // A new member of a range has its replica before it has the data.
            if (RangeList.find(node.database, range.id)?.isUsable != true) {
                if (replica.canServe) throw AssertionError("${node.id} serves ${range.label} without its data")
                continue
            }
            node.lastCheckedIndexes[range.id] = index

            val state = State(range, AppliedState(node.database, range).scan(Scan(range.start, end = null, limit = 1_000)).entries)
            val expected = statesOf.getOrPut(range.id) { mutableMapOf() }.getOrPut(index) { state }
            if (state != expected) throw AssertionError("${node.id} holds $state after entry $index, another node held $expected")
        }
    }

    /** Whether some node held data that gives this answer. Clients cannot tell how old the data was. */
    fun explains(request: Request, response: Any?): Boolean = when (request) {
        is Request.Get -> statesWith(request.key).any { state -> state.entries.firstOrNull { it.key == request.key }?.value == response }
        is Request.ReadPage -> statesWith(request.scan.start).any { state -> state.toModel().page(request.scan) == response }
        is Request.Apply, is Request.Split -> error("$request reads nothing")
    }

    /** Everything that some node held in a range while that range held [key]. */
    private fun statesWith(key: Bytes): List<State> = (statesOf - KeyRange.CLUSTER.id).values.flatMap { it.values }.filter { key in it.range }

    private data class State(val range: KeyRange, val entries: List<Entry>) {
        fun toModel() = StoreModel(entries.associate { it.key to it.value }, setOfNotNull(range.end))
    }
}
