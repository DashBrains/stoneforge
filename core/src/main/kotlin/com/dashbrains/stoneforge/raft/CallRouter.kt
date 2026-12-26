package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.storage.AppliedState
import io.microraft.executor.RaftNodeExecutor
import java.util.Random
import java.util.concurrent.CompletableFuture
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

private const val TICK_MILLIS = 100L

/** Long enough for a new leader to take over. That took 3 to 6 seconds in 400 simulated elections. */
private const val CALL_TICKS = 80
private const val BEST_EFFORT_TICKS = 10

/**
 * Answers the calls made on this node, whichever node leads. It passes writes to the leader. All
 * reads use this node's own data. A strong read first waits until [LeaderChecks] calls that data
 * current. The router also serves the requests of other nodes while this node leads.
 *
 * Everything except [write] and [read] runs on [executor].
 */
internal class CallRouter(
    private val nodeId: String,
    private val raft: LocalRaft,
    private val ownData: OwnData,
    private val executor: RaftNodeExecutor,
    private val random: Random,
    private val send: (target: String, message: ReplicaMessage) -> Boolean,
) : AutoCloseable {

    private val calls = mutableSetOf<RoutedCall<*>>()
    private val checks = LeaderChecks(nodeId, raft, random, ownData::appliedIndex, send)

    /** The writes that the leader has not answered, by the ID of the request. */
    private val sentWrites = mutableMapOf<Long, WriteCall>()
    private var isTicking = false

    @Volatile
    private var isClosed = false

    fun write(write: Write): CompletableFuture<WriteResult> = start(WriteCall(write))

    fun <T> read(consistency: Consistency, operation: (AppliedState) -> T): CompletableFuture<T> = when (consistency) {
        Consistency.STRONG -> start(StrongRead(operation))
        Consistency.BEST_EFFORT -> start(BestEffortRead(operation))
        Consistency.EVENTUAL -> try {
            CompletableFuture.completedFuture(ownData.read(operation))
        } catch (failure: StoreException) {
            CompletableFuture.failedFuture(failure)
        }
    }

    fun receive(sender: String, message: ReplicaMessage.Call) {
        when (message) {
            is ReplicaMessage.WriteRequest -> raft.replicate(message.write).whenComplete { result, failure ->
                val answer = if (failure == null) {
                    ReplicaMessage.WriteAnswer(message.callId, result)
                } else {
                    ReplicaMessage.CallFailed(message.callId, hadNoEffect = failure is StoreException.Unavailable)
                }
                send(sender, answer)
            }
            is ReplicaMessage.ReadIndexRequest -> raft.confirmLead().whenComplete { confirmed, failure ->
                val answer = if (failure == null) {
                    ReplicaMessage.ReadIndex(message.callId, confirmed.commitIndex)
                } else {
                    ReplicaMessage.CallFailed(message.callId, hadNoEffect = true)
                }
                send(sender, answer)
            }
            // The network can repeat an answer. Only the first one counts, because the write may have moved on.
            is ReplicaMessage.WriteAnswer -> sentWrites.remove(message.callId)?.onAnswer(message.result)
            is ReplicaMessage.ReadIndex -> checks.onIndex(message.callId, message.index)
            is ReplicaMessage.CallFailed -> {
                val write = sentWrites.remove(message.callId) ?: return checks.onFailure(message.callId)
                write.onRefusal(message.hadNoEffect)
            }
        }
    }

    /** Fails the calls that still wait. Call this when the node no longer takes part in the cluster. */
    override fun close() {
        isClosed = true
        calls.toList().forEach { it.giveUp() }
    }

    private fun <T> start(call: RoutedCall<T>): CompletableFuture<T> {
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
        checks.onTick()
    }

    /** A call that this node has not answered yet. */
    private abstract inner class RoutedCall<T>(private var ticksLeft: Int) {
        val result = CompletableFuture<T>()

        fun start() {
            calls += this
            if (!isTicking) {
                isTicking = true
                executor.schedule(::tick, TICK_MILLIS, TimeUnit.MILLISECONDS)
            }

            begin()
        }

        fun onTick() {
            if (--ticksLeft <= 0) onTimeout() else onWait()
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

        protected fun fail(failure: StoreException) {
            forget()
            result.completeExceptionally(failure)
        }

        protected open fun forget() {
            calls -= this
        }
    }

    private inner class WriteCall(private val write: Write) : RoutedCall<WriteResult>(CALL_TICKS) {

        /** The ID of the request that has no answer yet. */
        private var requestId: Long? = null

        /** Whether the write can still take effect. It is never sent again while that is so. */
        private var isInDoubt = false
        private var isAttemptDue = false
        private var lastFailure: Throwable? = null

        override fun begin() = attempt()

        override fun onWait() {
            if (isAttemptDue) attempt()
        }

        fun onAnswer(answer: WriteResult) = finish(answer)

        fun onRefusal(hadNoEffect: Boolean) {
            requestId = null
            onFailure(if (hadNoEffect) StoreException.Unavailable() else StoreException.OutcomeUnknown())
        }

        override fun giveUp() = fail(if (isInDoubt) StoreException.OutcomeUnknown() else StoreException.Unavailable(lastFailure))

        override fun forget() {
            super.forget()
            requestId?.let(sentWrites::remove)
        }

        private fun attempt() {
            isAttemptDue = false

            when (val leader = raft.leaderId) {
                null -> isAttemptDue = true
                nodeId -> {
                    isInDoubt = true
                    raft.replicate(write).whenComplete { result, failure -> if (failure == null) finish(result) else onFailure(failure as StoreException) }
                }
                else -> {
                    isInDoubt = send(leader, ReplicaMessage.WriteRequest(openRequest(), write))
                    isAttemptDue = !isInDoubt
                }
            }
        }

        /** Returns the ID for the next request. It stays the same until an answer arrives. */
        private fun openRequest(): Long = requestId ?: random.nextLong().also {
            requestId = it
            sentWrites[it] = this
        }

        private fun onFailure(failure: StoreException) {
            if (failure !is StoreException.Unavailable) return fail(failure)

            isInDoubt = false
            lastFailure = failure.cause
            isAttemptDue = true
        }
    }

    private open inner class StrongRead<T>(private val operation: (AppliedState) -> T, ticks: Int = CALL_TICKS) :
        RoutedCall<T>(ticks), WaitingRead {

        override fun begin() = checks.join(this)

        override fun onCurrent() = finishWithOwnData()

        override fun onCheckFailed() = Unit

        override fun giveUp() = fail(StoreException.Unavailable(checks.lastFailure))

        override fun forget() {
            super.forget()
            checks.leave(this)
        }

        protected fun finishWithOwnData() {
            val value = try {
                ownData.read(operation)
            } catch (failure: StoreException) {
                return fail(failure)
            }

            finish(value)
        }
    }

    private inner class BestEffortRead<T>(operation: (AppliedState) -> T) : StrongRead<T>(operation, BEST_EFFORT_TICKS) {

        /** No leader can confirm the read at the moment. */
        override fun onCheckFailed() = finishWithOwnData()

        override fun onTimeout() = finishWithOwnData()
    }
}
