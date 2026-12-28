package com.dashbrains.stoneforge.simulation

import com.dashbrains.stoneforge.raft.MembersPlan
import com.dashbrains.stoneforge.raft.MembersStep
import com.dashbrains.stoneforge.raft.Move
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.RangeList
import com.dashbrains.stoneforge.storage.RemovedReplicas
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Moves the copy of one range from a node that is up to another one, one change of the members after the other. */
internal fun SimulatedCluster.move(rangeId: Long, from: String, to: String) = advanceUntil(rangeId, Move(from, to)) { it is MembersStep.Done }

/** Goes on with the [plan] until the first step that [isLast]. */
internal fun SimulatedCluster.advanceUntil(rangeId: Long, plan: MembersPlan, isLast: (MembersStep) -> Boolean) {
    val answers = mutableListOf<Any>()
    val end = loop.nowMillis + 60_000
    while (loop.nowMillis < end) {
        // Any node can go on with the move. The leader refuses a step while the one before is not committed.
        val node = runningNodes[answers.size % runningNodes.size]
        val step = node.replicas.advance(rangeId, plan)
        loop.runUntil(9_000, step::isDone)
        if (step.isDone && !step.isCompletedExceptionally && isLast(step.join())) return

        answers += step.handle { answer, failure -> "${node.id}: ${answer ?: failure}" }.getNow("${node.id}: nothing")
        loop.runFor(100)
    }

    error("the range did not reach the end of $plan: ${answers.takeLast(10)}")
}

internal fun SimulatedCluster.moveStep(rangeId: Long, from: String, to: String): MembersStep =
    awaitCall { it.replicas.advance(rangeId, Move(from, to)) }

/** Whether the node [id] has a replica of the range on its disk. */
internal fun SimulatedCluster.keeps(id: String, rangeId: Long): Boolean = RangeList.find(runningNode(id).database, rangeId) != null

/** Runs the cluster until the node [id] has deleted its replica of [range], and checks that it left only the note with its [number]. */
internal fun SimulatedCluster.awaitDeletion(id: String, range: KeyRange, number: Long = 0) {
    assertTrue(loop.runUntil(10_000) { !keeps(id, range.id) }, "$id keeps its replica of ${range.label}")

    val node = runningNode(id)
    assertTrue(node.held.none { it.range.id == range.id })
    assertEquals(number, RemovedReplicas.highestNumber(node.database, range.id))
    if (!range.isCluster) assertEquals(emptyList(), contentsOf(node).filter { it.key in range }, "$id keeps data of ${range.label}")
}
