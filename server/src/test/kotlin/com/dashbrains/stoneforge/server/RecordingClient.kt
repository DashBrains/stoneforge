package com.dashbrains.stoneforge.server

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.KeyValueStore
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.history.Call
import com.dashbrains.stoneforge.history.RandomRequests
import com.dashbrains.stoneforge.history.Request
import com.dashbrains.stoneforge.history.execute
import java.util.Collections
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/** Issues calls from any thread and records what they observe. */
internal class RecordingClient(private val store: KeyValueStore, private val requests: RandomRequests) {

    private val calls = Collections.synchronizedList(mutableListOf<Call>())

    @Volatile
    private var seenValue: Bytes? = null

    val history: List<Call> get() = synchronized(calls) { calls.toList() }

    val answerCount: Int get() = synchronized(calls) { calls.count { it.end != null } }

    fun issueRandomCall() = issue(synchronized(requests) { requests.next(seenValue) })

    /** Records a read of every key the clients use, once the store answers it. */
    fun readEverything() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
        while (System.nanoTime() < deadline) if (issue(requests.readEverything)) return

        error("the store did not recover")
    }

    /** Returns whether the store answered. */
    private fun issue(request: Request): Boolean {
        // Recorded first, because the write may take effect even if this thread fails before it gets an answer.
        val call = Call(request, start = System.nanoTime())
        calls += call

        val response = try {
            store.execute(request).get(60, TimeUnit.SECONDS)
        } catch (failure: ExecutionException) {
            when (failure.cause) {
                is StoreException.OutcomeUnknown -> return false
                is StoreException -> calls -= call
                else -> throw failure
            }

            return false
        }
        call.response = response
        call.end = System.nanoTime()
        if (request is Request.Get) seenValue = call.response as Bytes?

        return true
    }
}
