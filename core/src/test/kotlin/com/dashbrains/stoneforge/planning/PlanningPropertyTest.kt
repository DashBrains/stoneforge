package com.dashbrains.stoneforge.planning

import com.dashbrains.stoneforge.storage.NodeState
import java.util.Random
import java.util.concurrent.atomic.AtomicInteger
import java.util.stream.LongStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val SEED_COUNT = 3_000L
private const val MIB = 1024 * 1024L

/** Lets the decision run on random clusters until it has nothing left to do. A failure names its seed. */
class PlanningPropertyTest {

    @Test
    fun `every random cluster ends complete and even`() {
        val repaired = AtomicInteger()
        val moved = AtomicInteger()
        LongStream.range(0, SEED_COUNT).parallel().forEach { seed ->
            val random = Random(seed)
            val voterCount = listOf(1, 3, 3, 3, 5)[random.nextInt(5)]
            val model = PlanningModel(random, voterCount)
            try {
                model.fill(random, voterCount)
                val before = model.ranges.values.associate { it.id to it.voters }
                model.disturb(random)
                if (model.nodes.values.any { it.health == NodeHealth.LOST }) repaired.incrementAndGet()
                settle(model)
                requireComplete(model, voterCount)
                requireEven(model)
                if (model.ranges.values.any { it.voters != before[it.id] }) moved.incrementAndGet()
            } catch (failure: Throwable) {
                throw AssertionError("seed $seed failed with ${model.nodes} and ${model.ranges.values}, running ${model.running}: ${failure.message}", failure)
            }
        }

        assertTrue(repaired.get() > SEED_COUNT / 4, "too few clusters lost a node to prove anything: $repaired")
        assertTrue(moved.get() > SEED_COUNT / 2, "too few clusters changed to prove anything: $moved")
    }

    /** Some ranges start in the middle of a change that nobody remembers. */
    private fun PlanningModel.fill(random: Random, voterCount: Int) {
        val ids = (1..maxOf(3, voterCount) + random.nextInt(10 - maxOf(3, voterCount))).map { "n$it" }
        for (id in ids) nodes[id] = NodeView(if (random.nextInt(8) == 0) NodeState.LEAVING else NodeState.ACTIVE, NodeHealth.UP)

        val isHeavy = random.nextBoolean()
        for (id in 0L until 1 + random.nextInt(30)) {
            val order = ids.shuffled(random).let { if (random.nextBoolean()) it.sorted() else it }
            val difference = listOf(-1, 0, 0, 0, 0, 1)[random.nextInt(6)]
            val count = (voterCount + difference).coerceIn(1, ids.size)
            val learner = order.drop(count).take(if (random.nextInt(5) == 0) 1 else 0)
            ranges[id] = RangeView(id, order.take(count).toSet(), learner.toSet(), sizeBytes = if (isHeavy) random.nextInt(500) * MIB else 0)
        }
    }

    /** Nodes fail and come back or are lost, ranges split, and the planning node changes, all in the middle of the changes. */
    private fun PlanningModel.disturb(random: Random) {
        repeat(random.nextInt(200)) { step ->
            val id = nodes.keys.toList().pick()
            when (random.nextInt(24)) {
                0 -> if (nodes.getValue(id).isUp && canLose(id)) setHealth(id, NodeHealth.DOWN)
                1, 2 -> setHealth(id, NodeHealth.UP)
                3 -> if (nodes.getValue(id).health == NodeHealth.DOWN) setHealth(id, NodeHealth.LOST)
                4 -> running.clear()
                5 -> if (step % 4 == 0) split(1_000L + step)
                in 6..11 -> plan()
                else -> goOn()
            }
        }

        for ((id, node) in nodes.toMap()) if (node.health == NodeHealth.DOWN) setHealth(id, if (random.nextBoolean()) NodeHealth.LOST else NodeHealth.UP)
    }

    private fun settle(model: PlanningModel) {
        repeat(20_000) {
            if (model.isIdle) return

            model.plan()
            repeat(3) { model.goOn() }
        }

        error("the changes do not come to an end")
    }

    private fun requireComplete(model: PlanningModel, voterCount: Int) {
        val usable = model.nodes.filterValues(NodeView::isTarget).keys

        for (range in model.ranges.values) {
            assertTrue(range.voters.intersect(range.learners).isEmpty(), "a node is a member twice in $range")
            if (usable.size >= voterCount) {
                assertEquals(voterCount, range.voters.size, "$range")
                assertTrue(usable.containsAll(range.voters), "$range is not on $usable")
                assertEquals(emptySet(), range.learners, "$range")
            } else {
                assertTrue(range.voters.containsAll(usable), "$range could have a copy on each of $usable")
            }
        }
    }

    private fun requireEven(model: PlanningModel) {
        val view = model.view
        if (view.nodes.values.count(NodeView::isTarget) >= view.voterCount) assertEquals(null, unevenNodes(view))
    }
}
