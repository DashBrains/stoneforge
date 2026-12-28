package com.dashbrains.stoneforge.simulation

/** Longer than the planner needs to give up the replacement of a node that is back. */
private const val SAFE_MILLIS = 2_000L

/**
 * Changes the nodes of a cluster that plans its changes itself. One node joins, one is lost for good and one leaves, each at a random
 * moment. Nobody asks for any change of a range. Some time after its removal, the node that left comes back with its disk.
 */
internal class PlannedNodes(private val cluster: SimulatedCluster) {
    val lost: String
    val leaving: String

    /** Whether the list of the nodes says that [leaving] leaves. */
    var hasLeft = false
        private set

    /** Whether the cluster has removed [leaving] from the list. */
    var isRemoved = false
        private set

    private val random = cluster.random

    /** The nodes that should hold the ranges at the end. */
    val remaining: Set<String> get() = cluster.nodeIds.toSet() - leaving

    init {
        val chosen = cluster.founders.shuffled(random).take(2)
        lost = chosen.first()
        leaving = chosen.last()

        cluster.loop.runFor(5_000 + random.nextLong(10_000))
        cluster.join(NEW_NODE, powerFails = true)
        cluster.loop.after(random.nextLong(40_000)) { loseOne() }
        cluster.loop.after(random.nextLong(40_000), ::leave)
        awaitRemoval()
    }

    /**
     * Destroys the node at a moment at which every range can do without it. While another node is cut off, or a range has only two
     * voters because one is being replaced, the loss would be a second failure, which three copies do not survive. A replacement of
     * a node that has just come back can still take its next step until the planner gives it up, so the moment has to last.
     */
    private fun loseOne(safeSince: Long? = null) {
        val now = cluster.loop.nowMillis
        val since = if (isEveryRangeWhole()) safeSince ?: now else null

        if (since != null && now - since >= SAFE_MILLIS) cluster.lose(lost) else cluster.loop.after(100) { loseOne(since) }
    }

    private fun isEveryRangeWhole(): Boolean {
        val running = cluster.runningNodes
        val areAllConnected = running.size == cluster.nodeIds.size && running.all { cluster.network.reachableFrom(it).size == running.size - 1 }

        return areAllConnected && running.all { node -> node.held.all { it.effectiveMembers.voting.size >= cluster.copies } }
    }

    private fun awaitRemoval() {
        isRemoved = cluster.runningNodes.any { it.membership.nodes[leaving]?.isRemoved == true }
        if (!isRemoved) return cluster.loop.after(100, ::awaitRemoval)

        cluster.retire(leaving)
        cluster.loop.after(random.nextLong(20_000)) { cluster.startOutside(leaving) }
    }

    /** Asks random nodes until one of them has stored it. */
    private fun leave() {
        val nodes = cluster.runningNodes.filter { it.started.isDone }
        if (nodes.isEmpty()) return cluster.loop.after(100, ::leave)

        val answer = nodes[random.nextInt(nodes.size)].membership.registry.leave(leaving)
        cluster.loop.after(9_000) { if (answer.isDone && !answer.isCompletedExceptionally) hasLeft = true else leave() }
    }
}
