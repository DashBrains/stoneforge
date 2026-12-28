package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.StoreException
import io.microraft.executor.RaftNodeExecutor
import java.util.concurrent.CompletableFuture
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/** Keeps deadlines for calls on one executor. Entries can start calls from any thread. */
internal class PendingCalls(
    private val executor: RaftNodeExecutor,
    private val afterTick: () -> Unit = {},
) : AutoCloseable {

    private val calls = mutableSetOf<RoutedCall<*>>()
    private var isTicking = false

    @Volatile
    private var isClosed = false

    /** Fails the calls that still wait. Call this when the node no longer takes part in the cluster. */
    override fun close() {
        isClosed = true
        calls.toList().forEach { it.giveUp() }
    }

    fun <T> start(call: RoutedCall<T>): CompletableFuture<T> {
        // The host may not run the executor anymore.
        if (isClosed) return CompletableFuture.failedFuture(StoreException.Unavailable())

        try {
            executor.execute { if (isClosed) call.giveUp() else call.start() }
        } catch (stopped: RejectedExecutionException) {
            call.result.completeExceptionally(StoreException.Unavailable(stopped))
        }

        return call.result
    }

    /** One repeated task serves all calls. A timer for each would keep the data of a finished call in memory. */
    private fun tick() {
        isTicking = !isClosed && calls.isNotEmpty()
        if (!isTicking) return

        executor.schedule(::tick, TICK_MILLIS, TimeUnit.MILLISECONDS)
        calls.toList().forEach { it.onTick() }
        afterTick()
    }

    /** A call that this node has not answered yet. */
    abstract class RoutedCall<T>(private val pending: PendingCalls, protected val time: CallTime) {
        val result = CompletableFuture<T>()

        fun start() {
            pending.calls += this
            if (!pending.isTicking) {
                pending.isTicking = true
                pending.executor.schedule(pending::tick, TICK_MILLIS, TimeUnit.MILLISECONDS)
            }

            // A call that comes from another range may have used up its time there.
            if (time.ticksLeft > 0) begin() else onTimeout()
        }

        fun onTick() {
            if (this !in pending.calls) return

            if (--time.ticksLeft <= 0) onTimeout() else onWait()
        }

        protected abstract fun begin()

        /** Runs on each tick until the call ends. */
        protected open fun onWait() = Unit

        /** Ends the call with a failure that says whether it can have had an effect. */
        abstract fun giveUp()

        protected open fun onTimeout() = giveUp()

        protected fun finish(value: T) {
            forget()
            result.complete(value)
        }

        protected fun fail(failure: RuntimeException) {
            forget()
            result.completeExceptionally(failure)
        }

        protected open fun forget() {
            pending.calls -= this
        }
    }
}
