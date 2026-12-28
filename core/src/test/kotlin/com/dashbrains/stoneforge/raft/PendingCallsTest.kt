package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.storage.RangeLeftException
import io.microraft.executor.RaftNodeExecutor
import java.util.concurrent.CompletableFuture
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertIs

class PendingCallsTest {

    /** Runs when a call has passed the first check, and before the executor refuses it. */
    private var beforeRefusal: () -> Unit = {}

    private val pending = PendingCalls(
        object : RaftNodeExecutor {
            override fun execute(task: Runnable) {
                beforeRefusal()
                throw RejectedExecutionException()
            }

            override fun submit(task: Runnable) = execute(task)
            override fun schedule(task: Runnable, delay: Long, timeUnit: TimeUnit) = Unit
        },
    )

    /** Its caller was held up for so long that the node has deleted the replica meanwhile. */
    @Test
    fun `a call that comes too late for a replica that left goes on elsewhere`() {
        beforeRefusal = { pending.leave() }

        assertIs<RangeLeftException>(failureOf(pending.start(TestCall())))
    }

    @Test
    fun `a call that comes too late for a node that stops fails`() {
        assertIs<StoreException.Unavailable>(failureOf(pending.start(TestCall())))
    }

    private inner class TestCall : PendingCalls.RoutedCall<Unit>(pending, CallTime()) {
        override fun begin() = error("the executor runs nothing")
        override fun giveUp() = fail(StoreException.Unavailable())
    }

    private fun failureOf(call: CompletableFuture<*>): Throwable? = call.handle { _, failure -> failure }.getNow(null)
}
