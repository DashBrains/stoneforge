package com.dashbrains.stoneforge.history

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.KeyValueStore
import com.dashbrains.stoneforge.ScanPage
import com.dashbrains.stoneforge.StoreException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/** Issues calls and records what they observe. */
class RecordingClient(private val store: KeyValueStore, private val requests: RandomRequests, private val history: HistoryFile) {

    private var seenValue: Bytes? = null

    /** Returns whether the store answered. */
    fun issueRandomCall(): Boolean = issue(synchronized(requests) { requests.next(seenValue) }) != null

    /** Reads every key the clients use. Returns whether the store answered. */
    fun readEverything(): Boolean {
        var request = requests.readAll()

        while (true) {
            val page = issue(request)?.response as ScanPage? ?: return false
            request = requests.readAll(page.nextKey ?: return true)
        }
    }

    /** Returns `null` if the store did not answer. */
    private fun issue(request: Request): Answer? {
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

            return null
        }
        history.answered(call, response)
        if (request is Request.Get) seenValue = response as Bytes?

        return Answer(response)
    }

    private class Answer(val response: Any?)
}
