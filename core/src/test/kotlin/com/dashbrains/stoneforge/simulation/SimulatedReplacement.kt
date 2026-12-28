package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.raft.Replacement
import com.dashbrains.stoneforge.raft.ReplacementStep
import com.dashbrains.stoneforge.storage.KeyRange
import java.util.concurrent.CompletableFuture

private const val TICK_MILLIS = 100L
private const val STEP_TIMEOUT_MILLIS = 5_000L

/**
 * Replaces a node on the simulated cluster, in the range with the list of nodes first and in the others after it. At the
 * end it marks the old node as removed. Each tick runs on any node that is up and starts from what
 * that node has applied. It remembers nothing between two ticks, as if the node that runs the replacement
 * had died after every step and an operator had started it again on another one.
 */
internal class SimulatedReplacement(private val cluster: SimulatedCluster, old: String, new: String) {

    val replacement = Replacement(old, new)

    /** The committed steps with the range that they changed. */
    val steps = mutableListOf<Pair<Long, ReplacementStep>>()

    /** Runs right after a step was committed. */
    var afterStep: (rangeId: Long, step: ReplacementStep) -> Unit = { _, _ -> }

    var isDone = false
        private set

    var isPaused = false

    /** The nodes that may run a tick. The new node may not know all ranges yet, so it cannot tell when the last one is done. */
    var hostIds: () -> List<String> = { cluster.nodeIds - new }

    fun start() = tick()

    fun stepsIn(rangeId: Long): List<ReplacementStep> = steps.filter { it.first == rangeId }.map { it.second }

    private fun tick() {
        if (isDone) return

        val hosts = hostIds().mapNotNull(cluster::node).filter { it.started.isDone && it.isRunning }
        if (isPaused || hosts.isEmpty()) return tickLater()

        val host = hosts[cluster.random.nextInt(hosts.size)]
        // In key order, because a range always starts after the one it was cut from. The new node learns
        // of it with the data of that one.
        val open = (listOf(KeyRange.CLUSTER) + host.replicas.ranges).firstOrNull { !isComplete(host, it) }
        if (open == null) removeOld(host) else advance(host, open.id)
    }

    private fun removeOld(host: SimulatedCluster.Node) {
        val removal = host.membership.registry.remove(replacement.old)
        endStep(removal) { failure -> if (failure == null) isDone = true }
    }

    private fun isComplete(host: SimulatedCluster.Node, range: KeyRange): Boolean {
        val members = host.replicas[range.id].committedMembers

        return replacement.old !in members.all && replacement.new in members.voting && members.voting.size == cluster.founders.size
    }

    private fun tickLater() = cluster.loop.after(TICK_MILLIS, ::tick)

    /** The node that the host takes for the leader takes the step. Its answer can get lost. */
    private fun advance(host: SimulatedCluster.Node, rangeId: Long) {
        val leader = host.replicas[rangeId].leaderId?.let(cluster::node)?.takeIf { it.started.isDone }
        val replica = leader?.replicas?.let { it.all + it.cluster }?.find { it.range.id == rangeId } ?: return tickLater()
        val step: CompletableFuture<ReplacementStep> = replica.advance(replacement)
        endStep(step) { failure ->
            val taken = if (failure == null) step.join() else return@endStep
            if (taken !is ReplacementStep.Wait && taken != ReplacementStep.Done) {
                steps += rangeId to taken
                // In a task of its own, because a crash cannot come from inside the node that it ends.
                cluster.loop.after(0) { afterStep(rangeId, taken) }
            }
        }
    }

    /** Goes on with the next tick after the [answer], or without it if it takes too long. */
    private fun endStep(answer: CompletableFuture<*>, onAnswer: (Throwable?) -> Unit) {
        var hasEnded = false
        val next = {
            if (!hasEnded) {
                hasEnded = true
                tickLater()
            }
        }

        answer.whenComplete { _, failure ->
            onAnswer(failure)
            next()
        }
        cluster.loop.after(STEP_TIMEOUT_MILLIS, next)
    }
}
