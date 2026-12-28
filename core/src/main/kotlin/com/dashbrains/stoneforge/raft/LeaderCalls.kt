package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.StoreException
import java.util.Random
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

/** Answers may arrive on the peer's own outgoing stream after this node's stream breaks. */
private const val DISCONNECT_GRACE_TICKS = 5

/** Routes changes on one executor. An attempt stays in doubt until the first matching answer. */
internal class LeaderCalls(
    private val nodeId: String,
    private val pending: PendingCalls,
    private val random: Random,
    private val send: (target: String, rangeId: Long, message: ReplicaMessage.Call) -> PeerStream?,
) {
    /** Changes on the executor alone, but any thread may look a request up. */
    private val sentChanges = ConcurrentHashMap<Long, LeaderCall<*, *>>()

    /** Whether a request with this ID still waits for its answer. Any thread may ask. A request is here before it is sent. */
    fun awaits(callId: Long): Boolean = sentChanges.containsKey(callId)

    fun receive(sender: String, rangeId: Long, message: ReplicaMessage.Call): Boolean =
        sentChanges[message.callId]?.receive(sender, rangeId, message) ?: false

    fun connectionLost(stream: PeerStream) {
        for (call in sentChanges.values) call.onConnectionLost(stream)
    }

    abstract class LeaderCall<T, A : Any>(
        private val calls: LeaderCalls,
        time: CallTime,
        private val rangeId: Long,
        private val leaderId: () -> String?,
    ) : PendingCalls.RoutedCall<T>(calls.pending, time) {

        /** The ID of the request that has no answer yet. */
        private var requestId: Long? = null
        private var sentOn: PeerStream? = null
        private var sentTo: String? = null
        private var disconnectTicksLeft: Int? = null

        /** Whether the change can still take effect. A lost answer leaves it in doubt until the call ends. */
        private var isInDoubt = false
        private var isAttemptDue = false

        /** Whether this node gives up its replica. The call then makes no new attempt from here. */
        protected var isLeaving = false
            private set

        private var lastFailure: Throwable? = null

        override fun begin() = attempt()

        override fun onWait() {
            disconnectTicksLeft?.let { ticksLeft ->
                if (ticksLeft <= 1) return giveUp()

                disconnectTicksLeft = ticksLeft - 1
            }
            if (isAttemptDue) attempt()
        }

        protected open fun performHere(): CompletableFuture<A> = CompletableFuture.failedFuture(StoreException.Unavailable())

        protected abstract fun decode(answer: ReplicaMessage.Call): A?

        fun receive(sender: String, range: Long, message: ReplicaMessage.Call): Boolean {
            if (range != rangeId || sender != sentTo) return false
            if (message is ReplicaMessage.CallFailed) {
                onRefusal(message.hadNoEffect)
                return true
            }

            val answer = decode(message) ?: return false
            onAnswer(answer)

            return true
        }

        protected abstract fun request(id: Long): ReplicaMessage.Call

        protected abstract fun accept(answer: A)

        fun onConnectionLost(stream: PeerStream) {
            if (sentOn === stream && disconnectTicksLeft == null) disconnectTicksLeft = DISCONNECT_GRACE_TICKS
        }

        private fun onAnswer(answer: A) {
            closeRequest()
            isInDoubt = false
            accept(answer)
        }

        private fun onRefusal(hadNoEffect: Boolean) {
            closeRequest()
            onFailure(if (hadNoEffect) StoreException.Unavailable() else StoreException.OutcomeUnknown())
        }

        override fun leave() {
            isLeaving = true
            if (!isInDoubt) super.leave()
        }

        override fun giveUp() = fail(if (isInDoubt) StoreException.OutcomeUnknown() else StoreException.Unavailable(lastFailure))

        override fun forget() {
            super.forget()
            closeRequest()
        }

        private fun attempt() {
            isAttemptDue = false

            when (val leader = leaderId()) {
                null -> isAttemptDue = true
                calls.nodeId -> {
                    isInDoubt = true
                    performHere().whenComplete { answer, failure ->
                        if (!result.isDone) {
                            if (failure == null) onAnswer(answer) else onFailure(failure as StoreException)
                        }
                    }
                }
                else -> {
                    sentTo = leader
                    sentOn = calls.send(leader, rangeId, request(openRequest()))
                    isInDoubt = sentOn != null
                    isAttemptDue = !isInDoubt
                    if (!isInDoubt) sentTo = null
                }
            }
        }

        /** Returns the ID for the next request. It stays the same until an answer arrives. */
        private fun openRequest(): Long = requestId ?: generateSequence(calls.random::nextLong).first { !calls.awaits(it) }.also {
            requestId = it
            calls.sentChanges[it] = this
        }

        private fun closeRequest() {
            requestId?.let(calls.sentChanges::remove)
            requestId = null
            sentOn = null
            sentTo = null
            disconnectTicksLeft = null
        }

        private fun onFailure(failure: StoreException) {
            if (failure !is StoreException.Unavailable) return fail(failure)

            retryUnavailable(failure)
        }

        protected open fun retryUnavailable(failure: StoreException.Unavailable) = fail(failure)

        protected fun tryAgain(failure: StoreException.Unavailable) {
            isInDoubt = false
            if (isLeaving) return leave()

            lastFailure = failure.cause
            isAttemptDue = true
        }
    }
}
