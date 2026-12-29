package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.raft.Move
import com.dashbrains.stoneforge.range.RangeHolding
import java.util.concurrent.CompletableFuture

private const val TICK_MILLIS = 100L

/** A host that is cut off gets nowhere, so another one goes on after this time. */
private const val HOST_LIMIT_MILLIS = 20_000L

/** As many as the planner runs. */
private const val MAX_MOVES_AT_ONCE = 4

/**
 * Moves random ranges between random nodes with the code that a real node runs, until told to [stop]. A move
 * goes on with another host if its host crashes or takes too long. A split can leave a range with a learner or a voter too many,
 * because the new range gets the members of the old one in the middle of a move. Such a range is put right first.
 */
internal class SimulatedMoves(private val cluster: SimulatedCluster) {

    /** The finished moves with the ranges that they changed. */
    val done = mutableListOf<Pair<Long, Move>>()

    private val random = cluster.random
    private val active = mutableMapOf<Long, Run>()
    private var isStopping = false

    /** Whether no move runs anymore and every range has the right number of members. */
    val isSettled: Boolean get() = isStopping && active.isEmpty() && newestHoldings().all { it.isComplete }

    init {
        tick()
    }

    /** Starts no more moves, apart from those that put a range right. */
    fun stop() {
        isStopping = true
    }

    private fun tick() {
        active.values.toList().forEach(Run::goOn)

        if (active.size < MAX_MOVES_AT_ONCE) {
            val idle = newestHoldings().filter { it.range.id !in active }
            val broken = idle.filterNot { it.isComplete }
            val candidates = if (broken.isNotEmpty() || isStopping) broken else idle
            if (candidates.isNotEmpty()) {
                val holding = candidates.random(random)
                planFor(holding)?.let { active[holding.range.id] = Run(holding.range.id, it) }
            }
        }
        cluster.loop.after(TICK_MILLIS + if (isStopping) 0 else random.nextLong(2_000), ::tick)
    }

    /** What the nodes have heard, taken from the one that knows the newest members of each range. */
    private fun newestHoldings(): List<RangeHolding> = cluster.runningNodes.flatMap { it.replicas.locations.all }
        .groupBy { it.range.id }.toSortedMap().values.map { reports -> reports.maxBy(RangeHolding::membersIndex) }

    private val RangeHolding.voters: List<String> get() = members.voting.map { it.nodeId }.sorted()

    private val RangeHolding.learners: List<String> get() = members.all.map { it.nodeId }.sorted() - voters.toSet()

    private val RangeHolding.isComplete: Boolean get() = voters.size == cluster.copies && learners.isEmpty()

    private fun planFor(holding: RangeHolding): Move? {
        val from = holding.voters.random(random)
        val targets = when {
            holding.voters.size > cluster.copies -> holding.voters - from
            holding.learners.isNotEmpty() -> holding.learners
            else -> cluster.nodeIds - holding.voters.toSet()
        }

        return if (targets.isEmpty()) null else Move(from, targets.random(random))
    }

    private inner class Run(private val rangeId: Long, private val plan: Move) {
        private var host: SimulatedNode? = null
        private var result: CompletableFuture<*>? = null
        private var hostEnd = 0L

        fun goOn() {
            val current = host
            if (current != null && current.alive && current.isRunning && cluster.loop.nowMillis < hostEnd) return

            result?.cancel(false)
            val hosts = cluster.runningNodes.filter { it.started.isDone && it.isRunning }
            if (hosts.isEmpty()) return

            start(hosts.random(random))
        }

        private fun start(next: SimulatedNode) {
            host = next
            hostEnd = cluster.loop.nowMillis + HOST_LIMIT_MILLIS
            val attempt = next.changes.start(rangeId, plan)
            result = attempt

            attempt.whenComplete { _, failure ->
                if (result !== attempt || attempt.isCancelled) return@whenComplete

                when (failure) {
                    null -> {
                        done += rangeId to plan
                        active -= rangeId
                    }
                    // The members can be others than those in the report that led to the plan.
                    is IllegalArgumentException -> active -= rangeId
                    is StoreException -> host = null
                    else -> cluster.loop.after(0) { throw AssertionError("${next.id} gave up on $plan", failure) }
                }
            }
        }
    }

    private fun <T> List<T>.random(random: java.util.Random): T = this[random.nextInt(size)]
}
