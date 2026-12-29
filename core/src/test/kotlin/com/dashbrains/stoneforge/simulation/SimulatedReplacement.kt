package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.raft.MembersPlan
import com.dashbrains.stoneforge.raft.MembersStep
import com.dashbrains.stoneforge.raft.Replacement
import com.dashbrains.stoneforge.range.RangeChanges
import com.dashbrains.stoneforge.range.coversCluster
import com.dashbrains.stoneforge.range.description
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeState
import java.util.concurrent.CompletableFuture

private const val TICK_MILLIS = 100L

/** A node that is cut off gets nowhere, so another one goes on after this time. */
private const val HOST_LIMIT_MILLIS = 20_000L

/**
 * Drives a replacement one range at a time so crash tests can choose a step and preserve its order.
 * After about one in three committed steps, another host goes on without remembering earlier steps.
 * Once every range is done, the cluster's upkeep finalizes the removal.
 */
internal class SimulatedReplacement(private val cluster: SimulatedCluster, val old: String, new: String) {

    val replacement = Replacement(old, new)

    /** The committed steps with the range that they changed. */
    val steps = mutableListOf<Pair<Long, MembersStep>>()

    /** What the hosts reported, with their IDs. */
    val progress = mutableListOf<Pair<String, String>>()

    /** Runs right after a step was committed. */
    var afterStep: (rangeId: Long, step: MembersStep) -> Unit = { _, _ -> }

    var isDone = false
        private set

    /** A paused replacement asks for no further step. */
    var isPaused = false
        set(value) {
            field = value
            if (value) run?.end()
        }

    /** The nodes that may run the replacement. */
    var hostIds: () -> List<String> = { cluster.nodeIds - new - old }

    private var run: Run? = null

    fun start() = tick()

    fun stepsIn(rangeId: Long): List<MembersStep> = steps.filter { it.first == rangeId }.map { it.second }

    private fun tick() {
        if (isDone) return

        val current = run
        if (current == null) {
            run = nextHost()?.takeUnless { isPaused }?.let(::Run)
        } else if (!current.canGoOn) {
            current.end()
        } else {
            current.next()
        }
        cluster.loop.after(TICK_MILLIS, ::tick)
    }

    /** A node that has not heard of both nodes yet refuses the call. */
    private fun nextHost(): SimulatedNode? {
        val hosts = hostIds().mapNotNull(cluster::node).filter {
            it.started.isDone && it.isRunning && it.membership.nodes[replacement.new] != null
        }

        return if (hosts.isEmpty()) null else hosts[cluster.random.nextInt(hosts.size)]
    }

    private inner class Run(private val host: SimulatedNode) {
        private val end = cluster.loop.nowMillis + HOST_LIMIT_MILLIS
        private val changes = RangeChanges(
            nodes = { host.membership.nodes },
            advance = ::advance,
            problemWith = { CompletableFuture.completedFuture(null) },
            isStopping = { !host.alive || host.replicas.isStopping },
            executor = host.executor,
            clock = cluster.loop.clock,
        )
        private val done = mutableMapOf<Long, KeyRange>()
        private var waiting = false

        val canGoOn: Boolean get() = host.alive && host.isRunning && cluster.loop.nowMillis < end

        fun next() {
            val record = host.membership.nodes[old]
            if (record?.isRemoved == true) {
                isDone = true
                end()
                return
            }
            if (waiting || record?.state == NodeState.LEAVING) return

            val range = host.replicas.locations.all.firstOrNull { it.range.id !in done }?.range
            if (range == null && !coversCluster(done.values)) return

            waiting = true
            if (range != null) {
                changes.start(range.id, replacement).whenComplete { step, failure ->
                    if (failure == null) done[range.id] = range.copy(end = step.end)
                    finishAttempt(failure)
                }
            } else {
                host.membership.registry.leave(old).whenComplete { _, failure -> finishAttempt(failure) }
            }
        }

        private fun finishAttempt(failure: Throwable?) {
            if (run !== this) return

            waiting = false
            when (failure) {
                null -> Unit
                is StoreException.Unavailable, is StoreException.OutcomeUnknown -> reportFailure("cluster range", failure)
                else -> cluster.loop.after(0) { throw AssertionError("${host.id} gave up on $replacement", failure) }
            }
        }

        fun end() {
            if (run === this) run = null
            changes.close()
        }

        private fun advance(rangeId: Long, plan: MembersPlan): CompletableFuture<MembersStep> {
            val answer = host.replicas.advance(rangeId, plan)
            val part = "range ${KeyRange.labelOf(rangeId)}"
            answer.whenComplete { _, failure -> reportFailure(part, failure) }
            answer.thenAccept { step ->
                report("$part: ${step.description()}")
                val isChange = step is MembersStep.AddLearner || step is MembersStep.Remove || step is MembersStep.Promote
                if (!isChange) return@thenAccept

                steps += rangeId to step
                // In a task of its own, because a crash cannot come from inside the node that it ends.
                cluster.loop.after(0) {
                    if (cluster.random.nextInt(3) == 0) end()
                    afterStep(rangeId, step)
                }
            }

            return answer
        }

        private fun reportFailure(part: String, failure: Throwable?) {
            when (failure) {
                is StoreException.Unavailable -> report("$part: waiting for the range to be available")
                is StoreException.OutcomeUnknown -> report("$part: waiting to confirm the last step")
            }
        }

        private fun report(message: String) {
            val update = host.id to message
            if (progress.lastOrNull() != update) progress += update
        }
    }
}
