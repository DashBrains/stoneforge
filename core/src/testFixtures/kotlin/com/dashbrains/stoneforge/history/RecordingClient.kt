package com.dashbrains.stoneforge.history

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.KeyValueStore
import com.dashbrains.stoneforge.StoreException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/** Issues calls and records what they observe. */
class RecordingClient(private val store: KeyValueStore, private val requests: RandomRequests, private val history: HistoryFile) {

    private var seenValue: Bytes? = null

    /** Returns whether the store answered. */
    fun issueRandomCall(): Boolean = issue(synchronized(requests) { requests.next(seenValue) })

    /** Reads every key the clients use. Returns whether the store answered. */
    fun readEverything(): Boolean = requests.readEverything.all(::issue)

    private fun issue(request: Request): Boolean {
        // Recorded first, because the write may take effect even if this process ends before it gets an answer.
        val call = history.started(request)

        val response = try {
            store.execute(request).get(60, TimeUnit.SECONDS)
        } catch (failure: ExecutionException) {
            when (failure.cause) {
                is StoreException.OutcomeUnknown -> history.outcomeUnknown(call)
                is StoreException -> history.hadNoEffect(call)
                else -> throw failure
            }

            return false
        }
        history.answered(call, response)
        if (request is Request.Get) seenValue = response as Bytes?

        return true
    }
}
