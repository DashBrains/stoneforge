package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.Write
import com.dashbrains.stoneforge.WriteResult
import io.microraft.Ordered
import io.microraft.exception.LaggingCommitIndexException
import io.microraft.exception.RaftException
import io.microraft.executor.RaftNodeExecutor
import java.time.Duration
import java.util.Random
import java.util.concurrent.CompletableFuture
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

private const val TICK_MILLIS = 100L

/** Long enough for a new leader to take over. That took 3 to 6 seconds in 400 simulated elections. */
private const val CALL_TICKS = 80
private const val BEST_EFFORT_TICKS = 10
private const val REPEAT_TICKS = 10

/**
 * Answers the calls made on this node, whichever node leads. It passes writes to the leader. For a
 * strong read, it asks the leader how current this node's data must be and then reads that data.
 * It also serves the requests of other nodes while this node leads.
 *
 * Everything except [write] and [read] runs on [executor].
 */
internal class CallRouter(
    private val nodeId: String,
    private val raft: LocalRaft,
    private val executor: RaftNodeExecutor,
    private val random: Random,
    private val send: (target: String, message: ReplicaMessage) -> Boolean,
) : AutoCloseable {

    private val calls = mutableSetOf<RoutedCall<*>>()

    /** The calls with a request on its way, by the ID of the request. */
    private val requests = mutableMapOf<Long, RoutedCall<*>>()
    private var isTicking = false

    @Volatile
    private var isClosed = false

    fun write(write: Write): CompletableFuture<WriteResult> = start(WriteCall(write))

    fun <T> read(operation: ReadOperation, consistency: Consistency): CompletableFuture<T> = when (consistency) {
        Consistency.STRONG -> start(StrongRead(operation))
        Consistency.BEST_EFFORT -> start(BestEffortRead(operation))
        Consistency.EVENTUAL -> raft.readOwnData(operation)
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
            is ReplicaMessage.ReadIndexRequest -> raft.readAsLeader<Any?>(ReadOperation.Nothing).whenComplete { confirmed, failure ->
                val answer = if (failure == null) {
                    ReplicaMessage.ReadIndex(message.callId, confirmed.commitIndex)
                } else {
                    ReplicaMessage.CallFailed(message.callId, hadNoEffect = true)
                }
                send(sender, answer)
            }
            // The network can repeat an answer. Only the first one counts, because the call may have moved on.
            is ReplicaMessage.WriteAnswer, is ReplicaMessage.ReadIndex, is ReplicaMessage.CallFailed ->
                requests.remove(message.callId)?.receive(message)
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
    }

    /** A call that this node has not answered yet. */
    private abstract inner class RoutedCall<T>(private var ticksLeft: Int) {
        val result = CompletableFuture<T>()

        /** The ID of the request that has no answer yet. */
        private var requestId: Long? = null
        protected var lastFailure: Throwable? = null
        private var ticksToAttempt: Int? = null

        fun start() {
            calls += this
            if (!isTicking) {
                isTicking = true
                executor.schedule(::tick, TICK_MILLIS, TimeUnit.MILLISECONDS)
            }

            attempt()
        }

        fun onTick() {
            if (--ticksLeft <= 0) return onTimeout()

            ticksToAttempt = ticksToAttempt?.minus(1)
            if (ticksToAttempt == 0) {
                ticksToAttempt = null
                attempt()
            }
        }

        fun receive(answer: ReplicaMessage.Call) {
            requestId = null
            onAnswer(answer)
        }

        protected abstract fun attempt()

        protected abstract fun onAnswer(answer: ReplicaMessage.Call)

        /** Ends the call with a failure that says whether it can have had an effect. */
        abstract fun giveUp()

        protected open fun onTimeout() = giveUp()

        protected fun attemptIn(ticks: Int?) {
            ticksToAttempt = ticks
        }

        /** Returns the ID for the next request. It stays the same until an answer arrives. */
        protected fun openRequest(): Long = requestId ?: random.nextLong().also {
            requestId = it
            requests[it] = this
        }

        protected fun finish(value: T) {
            forget()
            result.complete(value)
        }

        protected fun fail(failure: StoreException) {
            forget()
            result.completeExceptionally(failure)
        }

        private fun forget() {
            calls -= this
            requestId?.let(requests::remove)
        }
    }

    private inner class WriteCall(private val write: Write) : RoutedCall<WriteResult>(CALL_TICKS) {

        /** Whether the write can still take effect. It is never sent again while that is so. */
        private var isInDoubt = false

        override fun attempt() {
            when (val leader = raft.leaderId) {
                null -> attemptIn(1)
                nodeId -> {
                    isInDoubt = true
                    raft.replicate(write).whenComplete { result, failure -> if (failure == null) finish(result) else onFailure(failure as StoreException) }
                }
                else -> {
                    isInDoubt = send(leader, ReplicaMessage.WriteRequest(openRequest(), write))
                    if (!isInDoubt) attemptIn(1)
                }
            }
        }

        override fun onAnswer(answer: ReplicaMessage.Call) {
            when (answer) {
                is ReplicaMessage.WriteAnswer -> finish(answer.result)
                is ReplicaMessage.CallFailed -> onFailure(if (answer.hadNoEffect) StoreException.Unavailable() else StoreException.OutcomeUnknown())
                else -> Unit
            }
        }

        override fun giveUp() = fail(if (isInDoubt) StoreException.OutcomeUnknown() else StoreException.Unavailable(lastFailure))

        private fun onFailure(failure: StoreException) {
            if (failure !is StoreException.Unavailable) return fail(failure)

            isInDoubt = false
            lastFailure = failure.cause
            attemptIn(1)
        }
    }

    private open inner class StrongRead<T>(private val operation: ReadOperation, ticks: Int = CALL_TICKS) : RoutedCall<T>(ticks) {

        /** This node's data answers the read once it has applied the log up to here. */
        private var readIndex: Long? = null

        override fun attempt() {
            readIndex?.let { return readOnceApplied(it) }

            when (val leader = raft.leaderId) {
                null -> onObstacle()
                nodeId -> raft.readAsLeader<T>(operation).whenComplete(::onResult)
                // Repeating the request is harmless, so a lost message costs only time.
                else -> if (send(leader, ReplicaMessage.ReadIndexRequest(openRequest()))) attemptIn(REPEAT_TICKS) else onObstacle()
            }
        }

        override fun onAnswer(answer: ReplicaMessage.Call) {
            when (answer) {
                is ReplicaMessage.ReadIndex -> {
                    readIndex = answer.index
                    attemptIn(null)
                    readOnceApplied(answer.index)
                }
                is ReplicaMessage.CallFailed -> onObstacle()
                else -> Unit
            }
        }

        override fun giveUp() = fail(StoreException.Unavailable(lastFailure))

        /** No leader can confirm the read at the moment. */
        protected open fun onObstacle(cause: Throwable? = null) {
            cause?.let { lastFailure = it }
            attemptIn(1)
        }

        private fun readOnceApplied(index: Long) {
            raft.readOnceApplied<T>(operation, index, Duration.ofMillis(TICK_MILLIS)).whenComplete(::onResult)
        }

        private fun onResult(ordered: Ordered<T>?, cause: Throwable?) {
            if (result.isDone) return

            when (cause) {
                null -> finish(checkNotNull(ordered).result)
                is LaggingCommitIndexException -> attemptIn(1)
                is RaftException -> onObstacle(cause)
                else -> fail(StoreException.Unavailable(cause))
            }
        }
    }

    private inner class BestEffortRead<T>(private val operation: ReadOperation) : StrongRead<T>(operation, BEST_EFFORT_TICKS) {

        private var isFallingBack = false

        override fun onObstacle(cause: Throwable?) = finishWithOwnData()

        override fun onTimeout() = finishWithOwnData()

        private fun finishWithOwnData() {
            if (isFallingBack) return

            isFallingBack = true
            raft.readOwnData<T>(operation).whenComplete { value, failure ->
                if (failure == null) finish(value) else fail(failure as StoreException)
            }
        }
    }
}
