package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.raft.MembersPlan
import com.dashbrains.stoneforge.raft.MembersStep
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeList
import com.dashbrains.stoneforge.storage.NodeState
import io.microraft.executor.RaftNodeExecutor
import org.slf4j.LoggerFactory
import java.time.Clock
import java.util.concurrent.CompletableFuture

private val logger = LoggerFactory.getLogger(RangeChanges::class.java)

/** Carries out plans for the members of ranges, one for each range at a time. It asks the leader of the range for one step after the other. */
internal class RangeChanges(
    private val nodes: () -> NodeList,
    private val advance: (Long, MembersPlan) -> CompletableFuture<MembersStep>,
    private val problemWith: (String) -> CompletableFuture<String?>,
    private val isStopping: () -> Boolean,
    private val executor: RaftNodeExecutor,
    private val clock: Clock,
) : AutoCloseable {
    private val lock = Any()
    private val active = mutableMapOf<Long, Run>()
    private var closed = false

    /**
     * The result is the last step. It fails with an [IllegalArgumentException] if the leader refuses the plan or the new node cannot get
     * the range. Cancelling stops after the current step. A call with the plan that already runs joins it.
     */
    fun start(rangeId: Long, plan: MembersPlan): CompletableFuture<MembersStep.Done> {
        val caller = CompletableFuture<MembersStep.Done>()
        val run = synchronized(lock) {
            if (closed || isStopping()) return CompletableFuture.failedFuture(StoreException.Unavailable())

            targetRefusal(plan)?.let { return CompletableFuture.failedFuture(it) }

            active[rangeId]?.let {
                if (it.plan != plan) {
                    return CompletableFuture.failedFuture(IllegalArgumentException("another change of range ${KeyRange.labelOf(rangeId)} is running"))
                }

                it.callers += caller
                return caller
            }

            Run(rangeId, plan, caller).also { active[rangeId] = it }
        }

        run.driver.dispatch(run::next)
        return caller
    }

    private fun targetRefusal(plan: MembersPlan): IllegalArgumentException? {
        val target = plan.newNode ?: return null

        return if (nodes()[target]?.state == NodeState.ACTIVE) null
        else IllegalArgumentException("node $target is not an active member of the cluster")
    }

    override fun close() {
        val callers = synchronized(lock) {
            closed = true
            active.values.flatMap { it.callers }.also { active.clear() }
        }

        for (caller in callers) caller.completeExceptionally(StoreException.Unavailable())
    }

    private inner class Run(val rangeId: Long, val plan: MembersPlan, first: CompletableFuture<MembersStep.Done>) {
        val callers = mutableListOf(first)
        val driver = MembersChangeDriver(executor, clock, hasEnded = ::hasEnded, fail = { finish(failure = it) }, progress = ::progress)
        private var lastProgress: String? = null

        /**
         * A target can leave while the readiness check is in flight. An add that already reached Raft can
         * still leave a learner behind, but the later steps will stop and upkeep will remove the learner.
         */
        fun next(): Unit = driver.whenReady(check = ::checkTarget) {
            val refusal = targetRefusal(plan)
            if (refusal != null) {
                finish(failure = refusal)
                return@whenReady
            }

            driver.advance("range ${KeyRange.labelOf(rangeId)}", operation = { advance(rangeId, plan) }, next = ::next) { finish(it) }
        }

        private fun checkTarget(): CompletableFuture<String?> {
            val refusal = targetRefusal(plan)
            if (refusal != null) return CompletableFuture.failedFuture(refusal)

            return plan.newNode?.let(problemWith) ?: CompletableFuture.completedFuture(null)
        }

        private fun progress(message: String) {
            if (message == lastProgress) return

            lastProgress = message
            logger.info("{}: {}", plan, message)
        }

        private fun hasEnded(): Boolean {
            if (isStopping()) finish(failure = StoreException.Unavailable())

            return synchronized(lock) {
                // Keep the range reserved until the answer to any outstanding step comes back.
                if (active[rangeId] === this && callers.all { it.isDone }) active.remove(rangeId)
                active[rangeId] !== this
            }
        }

        private fun finish(done: MembersStep.Done? = null, failure: Throwable? = null) {
            val cause = synchronized(lock) {
                if (active[rangeId] !== this) return

                active.remove(rangeId)
                if (isStopping()) StoreException.Unavailable() else failure
            }

            for (caller in callers) {
                if (cause == null) caller.complete(done) else caller.completeExceptionally(cause)
            }
        }
    }
}
