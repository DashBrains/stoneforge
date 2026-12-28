package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.raft.MembersStep
import com.dashbrains.stoneforge.raft.Move
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeList
import io.microraft.executor.RaftNodeExecutor
import org.slf4j.LoggerFactory
import java.time.Clock
import java.util.concurrent.CompletableFuture

private val logger = LoggerFactory.getLogger(RangeMoves::class.java)

/** Asks the leader to take one step at a time for each range being moved. */
internal class RangeMoves(
    private val nodes: () -> NodeList,
    private val advance: (Long, Move) -> CompletableFuture<MembersStep>,
    private val problemWith: (String) -> CompletableFuture<String?>,
    private val isStopping: () -> Boolean,
    private val executor: RaftNodeExecutor,
    private val clock: Clock,
) : AutoCloseable {
    private val lock = Any()
    private val active = mutableMapOf<Long, Run>()
    private var closed = false

    fun move(rangeId: Long, from: String, to: String): CompletableFuture<Unit> {
        val caller = CompletableFuture<Unit>()
        val run = synchronized(lock) {
            if (closed || isStopping()) return CompletableFuture.failedFuture(StoreException.Unavailable())

            active[rangeId]?.let {
                if (it.plan.from != from || it.plan.to != to) {
                    return CompletableFuture.failedFuture(IllegalArgumentException("range ${KeyRange.labelOf(rangeId)} is already moving"))
                }

                it.callers += caller
                return caller
            }

            if (from == to) return CompletableFuture.failedFuture(IllegalArgumentException("the source and destination must differ"))
            if (nodes()[to]?.isRemoved != false) {
                return CompletableFuture.failedFuture(IllegalArgumentException("node $to is not an active member of the cluster"))
            }

            Run(rangeId, Move(from, to), caller).also { active[rangeId] = it }
        }

        run.driver.dispatch(run::next)
        return caller
    }

    override fun close() {
        val callers = synchronized(lock) {
            closed = true
            active.values.flatMap { it.callers }.also { active.clear() }
        }

        for (caller in callers) caller.completeExceptionally(StoreException.Unavailable())
    }

    private inner class Run(val rangeId: Long, val plan: Move, first: CompletableFuture<Unit>) {
        val callers = mutableListOf(first)
        val driver = MembersChangeDriver(executor, clock, hasEnded = ::hasEnded, fail = ::finish, progress = ::progress)
        private var lastProgress: String? = null

        /**
         * Looks at the new node before every step. It can be lost and removed from the cluster meanwhile, and the move would then add it
         * to the range again.
         */
        fun next(): Unit = driver.whenReady(check = { problemWith(plan.to) }) {
            driver.advance("range ${KeyRange.labelOf(rangeId)}", operation = { advance(rangeId, plan) }, next = ::next) { finish() }
        }

        private fun progress(message: String) {
            if (message == lastProgress) return

            lastProgress = message
            logger.info("moving a range from {} to {}, {}", plan.from, plan.to, message)
        }

        private fun hasEnded(): Boolean {
            if (isStopping()) finish(StoreException.Unavailable())

            return synchronized(lock) {
                // Keep the range reserved until the answer to any outstanding step comes back.
                if (active[rangeId] === this && callers.all { it.isDone }) active.remove(rangeId)
                active[rangeId] !== this
            }
        }

        private fun finish(failure: Throwable? = null) {
            val cause = synchronized(lock) {
                if (active[rangeId] !== this) return

                active.remove(rangeId)
                if (isStopping()) StoreException.Unavailable() else failure
            }

            for (caller in callers) {
                if (cause == null) caller.complete(Unit) else caller.completeExceptionally(cause)
            }
        }
    }
}
