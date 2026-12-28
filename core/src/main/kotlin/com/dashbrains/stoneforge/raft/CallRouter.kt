package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.WriteResult
import com.dashbrains.stoneforge.storage.AppliedState
import com.dashbrains.stoneforge.storage.CallMovedException
import com.dashbrains.stoneforge.storage.OutsideRangeException
import com.dashbrains.stoneforge.storage.RangeLeftException
import io.microraft.executor.RaftNodeExecutor
import java.util.Random
import java.util.concurrent.CompletableFuture

/**
 * Answers the calls made on this node, whichever node leads. It passes changes to the leader. All
 * reads use this node's own data. A strong read first waits until [LeaderChecks] calls that data
 * current. The router also serves the requests of other nodes while this node leads.
 *
 * Calls fail with [OutsideRangeException] once this node knows that the range does not hold their keys, and with
 * [RangeLeftException] once this node gives up its replica.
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
    private val advanceHere: (MembersPlan, Long) -> CompletableFuture<MembersStep>,
) : AutoCloseable {

    private val checks = LeaderChecks(nodeId, raft, random, ownData::appliedIndex) { target, message -> send(target, message) != null }
    private val pending = PendingCalls(executor, checks::onTick)
    private val changes = LeaderCalls(nodeId, pending, random) { target, _, message -> send(target, message) }

    fun change(change: LogOperation.Change, time: CallTime): CompletableFuture<WriteResult> = pending.start(ChangeCall(change, time))

    fun advance(plan: MembersPlan, membersIndex: Long, time: CallTime): CompletableFuture<MembersStep> =
        pending.start(MembersCall(plan, membersIndex, time))

    fun <T> read(consistency: Consistency, time: CallTime, operation: (AppliedState) -> T): CompletableFuture<T> = when (consistency) {
        Consistency.STRONG -> pending.start(StrongRead(operation, time))
        Consistency.BEST_EFFORT -> pending.start(BestEffortRead(operation, CallTime(minOf(time.ticksLeft, CallTime.of(consistency).ticksLeft))))
        Consistency.EVENTUAL -> try {
            CompletableFuture.completedFuture(ownData.read(operation))
        } catch (failure: StoreException) {
            CompletableFuture.failedFuture(failure)
        } catch (moved: CallMovedException) {
            CompletableFuture.failedFuture(moved)
        }
    }

    fun receive(sender: String, message: ReplicaMessage.Call) {
        when (message) {
            is ReplicaMessage.ChangeRequest -> raft.replicate(message.change).whenComplete { result, failure ->
                reply(sender, message.callId, failure) { ReplicaMessage.ChangeAnswer(message.callId, result) }
            }
            is ReplicaMessage.MembersRequest -> advanceHere(message.plan, message.membersIndex).whenComplete { step, failure ->
                reply(sender, message.callId, failure) { ReplicaMessage.MembersAnswer(message.callId, step) }
            }
            is ReplicaMessage.ReadIndexRequest -> raft.confirmLead().whenComplete { confirmed, failure ->
                val answer = if (failure == null) {
                    ReplicaMessage.ReadIndex(message.callId, confirmed.commitIndex)
                } else {
                    ReplicaMessage.CallFailed(message.callId, hadNoEffect = true)
                }
                send(sender, answer)
            }
            is ReplicaMessage.ChangeAnswer, is ReplicaMessage.MembersAnswer -> changes.receive(sender, 0, message)
            is ReplicaMessage.ReadIndex -> checks.onIndex(message.callId, message.index)
            is ReplicaMessage.CallFailed -> if (!changes.receive(sender, 0, message)) checks.onFailure(message.callId)
            is ReplicaMessage.ReadRequest, is ReplicaMessage.ReadAnswer, is ReplicaMessage.ReadMoved -> Unit
        }
    }

    fun connectionLost(stream: PeerStream) = changes.connectionLost(stream)

    /** See [PendingCalls.leave]. */
    fun leave(): CompletableFuture<Unit> = pending.leave()

    override fun close() = pending.close()

    private inline fun reply(sender: String, callId: Long, failure: Throwable?, answer: () -> ReplicaMessage.Call) {
        send(sender, if (failure == null) answer() else ReplicaMessage.CallFailed(callId, failure is StoreException.Unavailable))
    }

    private inner class ChangeCall(private val change: LogOperation.Change, time: CallTime) : LeaderCalls.LeaderCall<WriteResult, ChangeResult>(changes, time, 0, raft::leaderId) {
        private var isMoved = false

        override fun performHere() = raft.replicate(change)

        override fun decode(answer: ReplicaMessage.Call) = (answer as? ReplicaMessage.ChangeAnswer)?.result

        override fun request(id: Long) = ReplicaMessage.ChangeRequest(id, change)

        override fun retryUnavailable(failure: StoreException.Unavailable) = tryAgain(failure)

        override fun accept(answer: ChangeResult) = when (answer) {
            is ChangeResult.Done -> finish(answer.result)
            ChangeResult.KeysMoved -> {
                isMoved = true
                // A node that gives up its replica may never apply the split.
                if (isLeaving) leave() else moveOn()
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

    private inner class MembersCall(private val plan: MembersPlan, private val membersIndex: Long, time: CallTime) :
        LeaderCalls.LeaderCall<MembersStep, MembersStep>(changes, time, 0, raft::leaderId) {

        /** The caller decides where to ask next. */
        override fun leftFailure() = StoreException.Unavailable()

        override fun performHere() = advanceHere(plan, membersIndex)

        override fun decode(answer: ReplicaMessage.Call) = (answer as? ReplicaMessage.MembersAnswer)?.step

        override fun request(id: Long) = ReplicaMessage.MembersRequest(id, plan, membersIndex)

        override fun accept(answer: MembersStep) = finish(answer)
    }

    private open inner class StrongRead<T>(private val operation: (AppliedState) -> T, time: CallTime) :
        PendingCalls.RoutedCall<T>(pending, time), WaitingRead {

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
            } catch (moved: CallMovedException) {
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
