package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.raft.Replacement
import com.dashbrains.stoneforge.raft.ReplacementStep
import com.dashbrains.stoneforge.range.NodeReplacement
import com.dashbrains.stoneforge.range.RangeHolding
import java.util.concurrent.CompletableFuture

private const val TICK_MILLIS = 100L

/** A node that is cut off gets nowhere, so another one goes on after this time. */
private const val HOST_LIMIT_MILLIS = 20_000L

/**
 * Replaces a node on the simulated cluster with the code that a real node runs. After every third committed step or
 * so, another node that is up goes on. It remembers nothing of the steps before, as if the node that ran the
 * replacement had died and an operator had started it again elsewhere.
 */
internal class SimulatedReplacement(private val cluster: SimulatedCluster, old: String, new: String) {

    val replacement = Replacement(old, new)

    /** The committed steps with the range that they changed. */
    val steps = mutableListOf<Pair<Long, ReplacementStep>>()

    /** What the hosts reported, with their IDs. */
    val progress = mutableListOf<Pair<String, String>>()

    /** Runs right after a step was committed. */
    var afterStep: (rangeId: Long, step: ReplacementStep) -> Unit = { _, _ -> }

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

    fun stepsIn(rangeId: Long): List<ReplacementStep> = steps.filter { it.first == rangeId }.map { it.second }

    private fun tick() {
        if (isDone) return

        val current = run
        if (current == null) {
            run = nextHost()?.takeUnless { isPaused }?.let(::Run)
        } else if (!current.canGoOn) {
            current.end()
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
        private val driver = NodeReplacement(
            nodeId = host.id,
            founders = cluster.founders.toSet(),
            nodes = { host.membership.nodes },
            ranges = { host.replicas.locations.all.map(RangeHolding::range) },
            advance = ::advance,
            problemWith = { CompletableFuture.completedFuture(null) },
            remove = host.membership.registry::remove,
            isStopping = { host.replicas.isStopping },
            executor = host.executor,
            clock = cluster.loop.clock,
        )

        val canGoOn: Boolean get() = host.alive && host.isRunning && cluster.loop.nowMillis < end

        init {
            driver.start(replacement.old, replacement.new) { progress += host.id to it }.whenComplete { _, failure ->
                if (run === this) run = null
                when (failure) {
                    null -> isDone = true
                    is StoreException -> Unit
                    else -> cluster.loop.after(0) { throw AssertionError("${host.id} gave up on $replacement", failure) }
                }
            }
        }

        fun end() {
            if (run === this) run = null
            driver.close()
        }

        private fun advance(rangeId: Long, replacement: Replacement): CompletableFuture<ReplacementStep> {
            val answer = host.replicas.advance(rangeId, replacement)
            answer.thenAccept { step ->
                val isChange = step is ReplacementStep.AddLearner || step is ReplacementStep.Remove || step is ReplacementStep.Promote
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
    }
}
