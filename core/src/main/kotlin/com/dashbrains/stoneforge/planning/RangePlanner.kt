package com.dashbrains.stoneforge.planning

import com.dashbrains.stoneforge.raft.MembersPlan
import com.dashbrains.stoneforge.raft.MembersStep
import com.dashbrains.stoneforge.range.RangeLocations
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeList
import com.dashbrains.stoneforge.storage.NodeState
import io.microraft.executor.RaftNodeExecutor
import org.slf4j.LoggerFactory
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

private const val INTERVAL_SECONDS = 1L

/** An operator has said that the node will not stay, so there is no point in waiting for it for long. */
private val LEAVING_NODE_LOST_AFTER = Duration.ofSeconds(30)

/** The node that planned before stops within about a second after it lost the lead, and its last step ends soon after. */
private val LEARNER_ABANDONED_AFTER = Duration.ofSeconds(30)
private val PAUSE_AFTER_FAILURE = Duration.ofSeconds(5)
private val PAUSE_AFTER_SLOW_CHANGE = Duration.ofMinutes(1)
private val SLOW_NODES_AVOIDED_FOR = Duration.ofDays(1)

private val logger = LoggerFactory.getLogger(RangePlanner::class.java)

/**
 * Keeps every range complete and spreads the data over the nodes. It runs on every node and plans only on the one that leads the
 * internal range. [planChanges] decides, and `RangeChanges` carries the plans out.
 *
 * Nothing about a plan is stored. The next one follows from the members of the ranges, so another node can go on at any time.
 *
 * Everything except [close] runs on [executor].
 */
internal class RangePlanner(
    private val nodeId: String,
    /** How many voters a complete range has. */
    private val voterCount: Int,
    /** Whether this node leads the internal range. */
    private val isLeading: () -> Boolean,
    private val nodes: () -> NodeList,
    /** The nodes that belong to the cluster, those without a record in the list included. */
    private val memberIds: () -> Set<String>,
    /** The nodes that accept messages from this one, and whose messages it accepts. */
    reachable: () -> Set<String>,
    private val locations: RangeLocations,
    private val change: (Long, MembersPlan) -> CompletableFuture<MembersStep.Done>,
    private val lostAfter: Duration,
    private val executor: RaftNodeExecutor,
    /** A clock that never steps back. */
    private val nanoTime: () -> Long,
) : AutoCloseable {
    private val running = mutableMapOf<Long, RunningChange>()

    /** Since when each learner has had no change on this node, by its range and its node. */
    private val learnersSince = mutableMapOf<Pair<Long, String>, Long>()

    /** By range, until when it is left alone. */
    private val pausedUntil = mutableMapOf<Long, Long>()

    /** By range, until another node has the copy or none was too slow for a day. */
    private val slowNodes = mutableMapOf<Long, SlowNodes>()

    private val contacts = NodeContacts({ memberIds() - nodeId }, reachable, nanoTime)

    /** The nodes whose loss is in the log already. */
    private var lostNodes = emptySet<String>()

    @Volatile
    private var isClosed = false

    fun start() = executor.schedule(::tick, INTERVAL_SECONDS, TimeUnit.SECONDS)

    /** Starts nothing more. Whoever owns the changes ends them. */
    override fun close() {
        isClosed = true
    }

    private fun tick() {
        if (isClosed) return

        try {
            contacts.look()
            if (isLeading()) plan() else stopPlanning()
        } finally {
            start()
        }
    }

    /** The new leader makes its own plans, and two of them for one range would undo each other. */
    private fun stopPlanning() {
        for ((rangeId, change) in running) {
            logger.info("node {} stops {}, because it no longer leads the list of nodes", nodeId, change.describe(rangeId))
            change.result.cancel(false)
        }

        running.clear()
        learnersSince.clear()
        pausedUntil.clear()
        slowNodes.clear()
        lostNodes = emptySet()
    }

    private fun plan() {
        val now = nanoTime()
        endChanges(now)
        noteLearners(now)
        pausedUntil.values.removeIf { now - it >= 0 }
        slowNodes.entries.removeIf { (rangeId, slow) -> rangeId !in running && now - slow.avoidedUntil >= 0 }

        val view = currentView(now)
        logLostNodes(view)
        for ((rangeId, plan) in planChanges(view)) {
            val started = RunningChange(plan, change(rangeId, plan), now)
            running[rangeId] = started
            logger.info("node {} starts {}", nodeId, started.describe(rangeId))
        }
    }

    private fun endChanges(now: Long) {
        if (running.isEmpty()) return

        val view = currentView(now)
        val ranges = view.ranges.associateBy(RangeView::id)

        for ((rangeId, change) in running.toList()) {
            val range = ranges.getValue(rangeId)
            when {
                change.result.isCompletedExceptionally -> {
                    // The reports that led to the plan were out of date. That is normal.
                    logger.info("node {} could not finish {}, because {}", nodeId, change.describe(rangeId), change.result.exceptionNow().message)
                    leaveAlone(rangeId, now + PAUSE_AFTER_FAILURE.toNanos())
                }
                change.result.isDone -> if (change.isOver(range, now)) {
                    logger.info("node {} finished {}", nodeId, change.describe(rangeId))
                    if (change.plan.newNode != null) slowNodes -= rangeId
                    running -= rangeId
                }
                else -> change.reasonToGiveUp(view, range, now)?.let { end ->
                    logger.info("node {} gives up {}, because {}", nodeId, change.describe(rangeId), end.reason)
                    change.result.cancel(false)
                    if (end.isTooSlow) change.plan.newNode?.let { avoid(it, rangeId, now) }
                    leaveAlone(rangeId, now + (if (end.isTooSlow) PAUSE_AFTER_SLOW_CHANGE else PAUSE_AFTER_FAILURE).toNanos())
                }
            }
        }
    }

    /** Without a node that can take the copies, nothing else would show in the log. */
    private fun logLostNodes(view: ClusterView) {
        val lost = view.nodes.filterValues { it.health == NodeHealth.LOST }.keys
        for (id in lost - lostNodes) logger.warn("node {} has been out of reach for too long. Its ranges go to other nodes, or wait for a new node if there is no other", id)

        lostNodes = lost
    }

    /** All notes about the range end together. Two slow nodes would otherwise take turns and lose what they have each time. */
    private fun avoid(slowNode: String, rangeId: Long, now: Long) {
        slowNodes[rangeId] = SlowNodes(slowNodes[rangeId]?.ids.orEmpty() + slowNode, now + SLOW_NODES_AVOIDED_FOR.toNanos())
    }

    private fun leaveAlone(rangeId: Long, until: Long) {
        running -= rangeId
        pausedUntil[rangeId] = until
    }

    private fun noteLearners(now: Long) {
        val learners = locations.all.flatMap { holding ->
            val rangeId = holding.range.id
            (holding.members.nodeIds - holding.members.votingNodeIds).filter { running[rangeId]?.plan?.newNode != it }.map { rangeId to it }
        }

        learnersSince.keys.retainAll(learners.toSet())
        for (learner in learners) learnersSince.putIfAbsent(learner, now)
    }

    private fun currentView(now: Long): ClusterView {
        val list = nodes()

        return ClusterView(
            voterCount = voterCount,
            nodes = memberIds().associateWith { NodeView(list[it]?.state ?: NodeState.ACTIVE, healthOf(it, list)) },
            ranges = locations.all.map { holding ->
                val id = holding.range.id
                val voters = holding.members.votingNodeIds
                val learners = holding.members.nodeIds - voters
                val abandoned = learners.filterTo(mutableSetOf()) {
                    val since = learnersSince[id to it]
                    since != null && now - since >= LEARNER_ABANDONED_AFTER.toNanos()
                }

                RangeView(id, voters, learners, locations.sizeOf(id), abandoned, slowNodes[id]?.ids.orEmpty(), isSetAside = id in pausedUntil)
            },
            running = running.mapValues { it.value.plan },
        )
    }

    private fun healthOf(id: String, list: NodeList): NodeHealth {
        val limit = if (list[id]?.state == NodeState.LEAVING) minOf(LEAVING_NODE_LOST_AFTER, lostAfter) else lostAfter
        val outOfReach = contacts.outOfReachFor(id)

        return when {
            outOfReach >= limit -> NodeHealth.LOST
            // Without its report, the node would look empty and get data that it does not need. A founder without a record gets none either.
            outOfReach > Duration.ZERO || !locations.hasReportOf(id) || list[id] == null -> NodeHealth.DOWN
            else -> NodeHealth.UP
        }
    }

    private fun RunningChange.describe(rangeId: Long): String = plan.describe(KeyRange.labelOf(rangeId))

    /** The nodes that took too long to copy a range. */
    private class SlowNodes(val ids: Set<String>, val avoidedUntil: Long)
}
