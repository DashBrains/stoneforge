package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.storage.AppliedState

/** Reads this node's own copy of the store. Any thread may do so, and the read runs on that thread. */
internal class OwnData(private val state: AppliedState, private val isServing: () -> Boolean) {

    val appliedIndex: Long get() = state.appliedIndex

    /** Fails with [StoreException.Unavailable] if the replica does not serve reads or the database cannot. */
    fun <T> read(operation: (AppliedState) -> T): T {
        if (!isServing()) throw StoreException.Unavailable()

        return try {
            operation(state)
        } catch (failure: Exception) {
            throw StoreException.Unavailable(failure)
        }
    }
}
