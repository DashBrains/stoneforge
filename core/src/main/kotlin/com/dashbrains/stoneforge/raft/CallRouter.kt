package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.storage.AppliedState
import com.dashbrains.stoneforge.storage.OutsideRangeException
import io.microraft.executor.RaftNodeExecutor
import java.util.Random
import java.util.concurrent.CompletableFuture
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/** Answers can still arrive on the peer's own outgoing stream. Give them about half a second. */
private const val DISCONNECT_GRACE_TICKS = 5

/**
 * Answers the calls made on this node, whichever node leads. It passes changes to the leader. All
 * reads use this node's own data. A strong read first waits until [LeaderChecks] calls that data
 * current. The router also serves the requests of other nodes while this node leads.
 *
 * Calls fail with [OutsideRangeException] once this node knows that the range does not hold their keys.
 *
 * Everything except the call entry points runs on [executor].
 */
internal class CallRouter(
    private val nodeId: String,
    private val raft: LocalRaft,
    private val ownData: OwnData,
    private val executor: RaftNodeExecutor,
    private val random: Random,
    private val send: (target: String, message: ReplicaMessage) -> PeerStream?,
    private val advanceHere: (Replacement, Long) -> CompletableFuture<ReplacementStep>,
) : AutoCloseable {

    private val calls = mutableSetOf<RoutedCall<*>>()
    private val checks = LeaderChecks(nodeId, raft, random, ownData::appliedIndex) { target, message -> send(target, message) != null }

    /** The changes that the leader has not answered, by the ID of the request. */
    private val sentChanges = mutableMapOf<Long, LeaderCall<*, *>>()
    private var isTicking = false

    @Volatile
    private var isClosed = false

    fun change(change: LogOperation.Change, time: CallTime): CompletableFuture<WriteResult> = start(ChangeCall(change, time))

    fun advance(replacement: Replacement, membersIndex: Long, time: CallTime): CompletableFuture<ReplacementStep> =
        start(ReplacementCall(replacement, membersIndex, time))

    fun <T> read(consistency: Consistency, time: CallTime, operation: (AppliedState) -> T): CompletableFuture<T> = when (consistency) {
        Consistency.STRONG -> start(StrongRead(operation, time))
        Consistency.BEST_EFFORT -> start(BestEffortRead(operation, time))
        Consistency.EVENTUAL -> try {
            CompletableFuture.completedFuture(ownData.read(operation))
        } catch (failure: StoreException) {
            CompletableFuture.failedFuture(failure)
        } catch (moved: OutsideRangeException) {
            CompletableFuture.failedFuture(moved)
        }
    }

    fun receive(sender: String, message: ReplicaMessage.Call) {
        when (message) {
            is ReplicaMessage.ChangeRequest -> raft.replicate(message.change).whenComplete { result, failure ->
                reply(sender, message.callId, failure) { ReplicaMessage.ChangeAnswer(message.callId, result) }
            }
            is ReplicaMessage.ReplacementRequest -> advanceHere(message.replacement, message.membersIndex).whenComplete { step, failure ->
                reply(sender, message.callId, failure) { ReplicaMessage.ReplacementAnswer(message.callId, step) }
            }
            is ReplicaMessage.ReadIndexRequest -> raft.confirmLead().whenComplete { confirmed, failure ->
                val answer = if (failure == null) {
                    ReplicaMessage.ReadIndex(message.callId, confirmed.commitIndex)
                } else {
                    ReplicaMessage.CallFailed(message.callId, hadNoEffect = true)
                }
                send(sender, answer)
            }
            // The network can repeat an answer. Only the first one counts, because the call may have moved on.
            is ReplicaMessage.ChangeAnswer -> (sentChanges[message.callId] as? ChangeCall)?.onAnswer(message.result)
            is ReplicaMessage.ReplacementAnswer -> (sentChanges[message.callId] as? ReplacementCall)?.onAnswer(message.step)
            is ReplicaMessage.ReadIndex -> checks.onIndex(message.callId, message.index)
            is ReplicaMessage.CallFailed -> {
                val change = sentChanges[message.callId] ?: return checks.onFailure(message.callId)
                change.onRefusal(message.hadNoEffect)
            }
        }
    }

    fun connectionLost(stream: PeerStream) {
        for (call in sentChanges.values) call.onConnectionLost(stream)
    }

    private inline fun reply(sender: String, callId: Long, failure: Throwable?, answer: () -> ReplicaMessage.Call) {
        send(sender, if (failure == null) answer() else ReplicaMessage.CallFailed(callId, failure is StoreException.Unavailable))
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
    private abstract inner class RoutedCall<T>(private val time: CallTime) {
        val result = CompletableFuture<T>()

        fun start() {
            calls += this
            if (!isTicking) {
                isTicking = true
                executor.schedule(::tick, TICK_MILLIS, TimeUnit.MILLISECONDS)
            }

            // A call that comes from another range may have used up its time there.
            if (time.ticksLeft > 0) begin() else onTimeout()
        }

        fun onTick() {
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
            calls -= this
        }
    }

    private abstract inner class LeaderCall<T, A>(time: CallTime) : RoutedCall<T>(time) {

        /** The ID of the request that has no answer yet. */
        private var requestId: Long? = null
        private var sentOn: PeerStream? = null
        private var disconnectTicksLeft: Int? = null

        /** Whether the change can still take effect. A lost answer leaves it in doubt until the call ends. */
        private var isInDoubt = false
        private var isAttemptDue = false

        private var lastFailure: Throwable? = null

        override fun begin() = attempt()

        override fun onWait() {
            disconnectTicksLeft?.let { ticksLeft ->
                if (ticksLeft <= 1) return giveUp()

                disconnectTicksLeft = ticksLeft - 1
            }
            if (isAttemptDue) attempt()
        }

        protected abstract fun performHere(): CompletableFuture<A>

        protected abstract fun request(id: Long): ReplicaMessage.Call

        protected abstract fun accept(answer: A)

        fun onConnectionLost(stream: PeerStream) {
            if (sentOn === stream && disconnectTicksLeft == null) disconnectTicksLeft = DISCONNECT_GRACE_TICKS
        }

        fun onAnswer(answer: A) {
            closeRequest()
            isInDoubt = false
            accept(answer)
        }

        fun onRefusal(hadNoEffect: Boolean) {
            closeRequest()
            onFailure(if (hadNoEffect) StoreException.Unavailable() else StoreException.OutcomeUnknown())
        }

        override fun giveUp() = fail(if (isInDoubt) StoreException.OutcomeUnknown() else StoreException.Unavailable(lastFailure))

        override fun forget() {
            super.forget()
            closeRequest()
        }

        private fun attempt() {
            isAttemptDue = false

            when (val leader = raft.leaderId) {
                null -> isAttemptDue = true
                nodeId -> {
                    isInDoubt = true
                    performHere().whenComplete { answer, failure ->
                        if (!result.isDone) {
                            if (failure == null) onAnswer(answer) else onFailure(failure as StoreException)
                        }
                    }
                }
                else -> {
                    sentOn = send(leader, request(openRequest()))
                    isInDoubt = sentOn != null
                    isAttemptDue = !isInDoubt
                }
            }
        }

        /** Returns the ID for the next request. It stays the same until an answer arrives. */
        private fun openRequest(): Long = requestId ?: random.nextLong().also {
            requestId = it
            sentChanges[it] = this
        }

        private fun closeRequest() {
            requestId?.let(sentChanges::remove)
            requestId = null
            sentOn = null
            disconnectTicksLeft = null
        }

        private fun onFailure(failure: StoreException) {
            if (failure !is StoreException.Unavailable) return fail(failure)

            retryUnavailable(failure)
        }

        protected open fun retryUnavailable(failure: StoreException.Unavailable) = fail(failure)

        protected fun tryAgain(failure: StoreException.Unavailable) {
            isInDoubt = false
            lastFailure = failure.cause
            isAttemptDue = true
        }
    }

    private inner class ChangeCall(private val change: LogOperation.Change, time: CallTime) : LeaderCall<WriteResult, ChangeResult>(time) {
        private var isMoved = false

        override fun performHere() = raft.replicate(change)

        override fun request(id: Long) = ReplicaMessage.ChangeRequest(id, change)

        override fun retryUnavailable(failure: StoreException.Unavailable) = tryAgain(failure)

        override fun accept(answer: ChangeResult) = when (answer) {
            is ChangeResult.Done -> finish(answer.result)
            ChangeResult.KeysMoved -> {
                isMoved = true
                moveOn()
            }
        }

        override fun onWait() {
            if (isMoved) moveOn() else super.onWait()
        }

        /** Until this node has applied the split, it would only find the same range again. */
        private fun moveOn() {
            if (!ownData.holds(change.keys)) fail(OutsideRangeException())
        }
    }

    private inner class ReplacementCall(private val replacement: Replacement, private val membersIndex: Long, time: CallTime) :
        LeaderCall<ReplacementStep, ReplacementStep>(time) {

        override fun performHere() = advanceHere(replacement, membersIndex)

        override fun request(id: Long) = ReplicaMessage.ReplacementRequest(id, replacement, membersIndex)

        override fun accept(answer: ReplacementStep) = finish(answer)
    }

    private open inner class StrongRead<T>(private val operation: (AppliedState) -> T, time: CallTime) :
        RoutedCall<T>(time), WaitingRead {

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
            } catch (moved: OutsideRangeException) {
                return fail(moved)
            }

            finish(value)
        }
    }

    private inner class BestEffortRead<T>(operation: (AppliedState) -> T, time: CallTime) : StrongRead<T>(operation, time) {

        /** No leader can confirm the read at the moment. */
        override fun onCheckFailed() = finishWithOwnData()

        override fun onTimeout() = finishWithOwnData()
    }
}
