package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.storage.AppliedState
import com.dashbrains.stoneforge.storage.OutsideRangeException

/** Reads this node's own copy of the store. Any thread may do so, and the read runs on that thread. */
internal class OwnData(private val state: AppliedState, private val isServing: () -> Boolean) {

    val appliedIndex: Long get() = state.appliedIndex

    /** Whether this node's range still holds all [keys]. If not, the ranges that do are open on this node. */
    fun holds(keys: List<Bytes>): Boolean = state.range.let { range -> keys.all { it in range } }

    /**
     * Fails with [StoreException.Unavailable] if the replica does not serve reads or the database
     * cannot, and with [OutsideRangeException] if another range holds a key.
     */
    fun <T> read(operation: (AppliedState) -> T): T {
        if (!isServing()) throw StoreException.Unavailable()

        return try {
            operation(state)
        } catch (moved: OutsideRangeException) {
            throw moved
        } catch (failure: Exception) {
            throw StoreException.Unavailable(failure)
        }
    }
}
