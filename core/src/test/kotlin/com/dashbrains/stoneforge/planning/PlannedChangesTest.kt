package com.dashbrains.stoneforge.planning

import com.dashbrains.stoneforge.raft.MembersPlan
import com.dashbrains.stoneforge.raft.Move
import com.dashbrains.stoneforge.raft.Removal
import com.dashbrains.stoneforge.raft.Replacement
import com.dashbrains.stoneforge.storage.NodeState
import kotlin.test.Test
import kotlin.test.assertEquals

private const val MIB = 1024 * 1024L

class PlannedChangesTest {
    private val up = NodeView(NodeState.ACTIVE, NodeHealth.UP)
    private val down = NodeView(NodeState.ACTIVE, NodeHealth.DOWN)
    private val lost = NodeView(NodeState.ACTIVE, NodeHealth.LOST)
    private val leaving = NodeView(NodeState.LEAVING, NodeHealth.UP)

    @Test
    fun `a voter too few comes before a lost one, and both before every move`() {
        val nodes = nodes("a", "b", "c", "d", "e") + mapOf("x" to lost, "y" to leaving)
        val ranges = listOf(range(1, "a", "b", "y"), range(2, "a", "b", "x"), range(3, "a", "b"))

        val plans = plansFor(nodes, ranges)

        assertEquals(listOf(3L, 2L, 1L), plans.map { it.first })
        assertEquals(listOf(Replacement(null, "c"), Replacement("x", "d"), Move("y", "e")), plans.map { it.second })
    }

    @Test
    fun `a learner that is up takes the free place, also if another node has less data`() {
        val nodes = nodes("a", "b", "c", "d") + ("x" to lost)
        val busy = range(9, "c", "b", "a", size = 100 * MIB)

        assertEquals(listOf(Replacement(null, "c")), plansFor(nodes, listOf(busy, range(1, "a", "b", learners = setOf("c")))).map { it.second })
        assertEquals(listOf(Replacement("x", "c")), plansFor(nodes, listOf(busy, range(1, "a", "b", "x", learners = setOf("c")))).map { it.second })
        val withoutLearner = plansFor(nodes + ("c" to down), listOf(busy, range(1, "a", "b", learners = setOf("c"))))
        assertEquals(listOf(1L to Replacement(null, "d")), withoutLearner)
    }

    @Test
    fun `a node that leaves or does not answer never gets a copy`() {
        val nodes = nodes("a", "b", "c") + mapOf("d" to leaving, "e" to down)
        val broken = listOf(range(1, "a", "b"), range(2, "a", "b", learners = setOf("d")))

        assertEquals(listOf(1L to Replacement(null, "c")), plansFor(nodes, broken))
        assertEquals(emptyList(), plansFor(nodes, listOf(range(1, "a", "b", "c"))))
    }

    @Test
    fun `a node that is down but not lost causes nothing`() {
        val nodes = nodes("a", "b", "d", "e") + ("c" to down)

        assertEquals(emptyList(), plansFor(nodes, listOf(range(1, "a", "b", "c"), range(2, "a", "b", "c"), range(3, "a", "b", "c"))))
        assertEquals(listOf(1L to Replacement("c", "d")), plansFor(nodes + ("c" to lost), listOf(range(1, "a", "b", "c"))))
    }

    @Test
    fun `a node that no longer belongs to the cluster is lost`() {
        assertEquals(listOf(1L to Replacement("gone", "c")), plansFor(nodes("a", "b", "c"), listOf(range(1, "a", "b", "gone"))))
    }

    @Test
    fun `a surplus voter goes, first the lost one, then one that leaves, then the one with the most data`() {
        val other = range(9, "b", "c", "d", size = 10 * MIB)
        val surplus = range(1, "a", "b", "c", "d")

        assertEquals(Removal("a", isLost = true), plansFor(nodes("b", "c", "d") + ("a" to lost), listOf(other, surplus)).first().second)
        assertEquals(Removal("a", isLost = false), plansFor(nodes("b", "c", "d") + ("a" to leaving), listOf(other, surplus)).first().second)
        val heavy = other.copy(voters = setOf("b"))
        assertEquals(Removal("b", isLost = false), plansFor(nodes("a", "b", "c", "d"), listOf(heavy.copy(isSetAside = true), surplus)).single().second)
    }

    /** With a voter down, taking another one away would leave two copies that can be used. */
    @Test
    fun `a surplus voter stays while another one is down`() {
        val nodes = nodes("a", "b", "c") + ("d" to down)

        assertEquals(emptyList(), plansFor(nodes, listOf(range(1, "a", "b", "c", "d"))))
    }

    @Test
    fun `an abandoned learner goes unless the range needs it`() {
        val nodes = nodes("a", "b", "c", "d")
        val learning = range(1, "a", "b", "c", learners = setOf("d"))

        assertEquals(emptyList(), plansFor(nodes, listOf(learning)))
        assertEquals(listOf(1L to Removal("d", isLost = false)), plansFor(nodes, listOf(learning.copy(abandoned = setOf("d")))))
        assertEquals(listOf(1L to Removal("d", isLost = true)), plansFor(nodes + ("d" to down), listOf(learning.copy(abandoned = setOf("d")))))

        val needed = learning.copy(abandoned = setOf("d"))
        assertEquals(listOf(1L to Replacement("c", "d")), plansFor(nodes + ("c" to lost), listOf(needed)))
        // The learner has to wait for its turn, because its node gets another copy right now.
        val running = mapOf<Long, MembersPlan>(2L to Replacement("c", "d"))
        val ranges = listOf(needed, range(2, "a", "b", "c"))
        assertEquals(emptyList(), plansFor(nodes + ("c" to lost), ranges, running))
    }

    @Test
    fun `a leaving node gives its ranges away one at a time, also while another node is down`() {
        val nodes = nodes("a", "b", "c", "d", "e") + mapOf("x" to leaving, "z" to down)
        val ranges = listOf(range(1, "a", "b", "x"), range(2, "a", "z", "x"))

        assertEquals(listOf(2L to Move("x", "c")), plansFor(nodes, ranges))
        assertEquals(emptyList(), plansFor(nodes, ranges, mapOf(1L to Move("x", "c"))))
    }

    @Test
    fun `a move for a leaving node goes on with the learner that an earlier one has left`() {
        val nodes = nodes("a", "b", "c", "d") + ("x" to leaving)
        val heavy = range(9, "a", "b", "d", size = 50 * MIB)

        assertEquals(Move("x", "d"), plansFor(nodes, listOf(range(1, "a", "b", "x", learners = setOf("d")), heavy)).first().second)
        // The leader refuses a move while another node is joining.
        assertEquals(emptyList(), plansFor(nodes + ("d" to down), listOf(range(1, "a", "b", "x", learners = setOf("d")))))
    }

    @Test
    fun `moves from the fullest node to the emptiest one until the rest is within the margin`() {
        val nodes = nodes("a", "b", "c")
        val ranges = listOf(range(1, "a", size = 10 * MIB), range(2, "a", size = 4 * MIB), range(3, "a", size = 1 * MIB), range(4, "b", size = 6 * MIB))

        // The loads are 18, 7 and 0 MiB. A move of range 1 would leave 7 and 11.
        assertEquals(listOf(1L to Move("a", "c")), plansFor(nodes, ranges, voterCount = 1))
        assertEquals(emptyList(), plansFor(nodes, ranges.drop(1).map { if (it.id == 4L) it else it.copy(sizeBytes = MIB) } + range(1, "c", size = 2 * MIB), voterCount = 1))
    }

    @Test
    fun `a range does not move if the nodes would only swap their loads`() {
        val nodes = nodes("a", "b")
        fun plansWith(difference: Long) = plansFor(nodes, listOf(range(1, "a", size = 99 * MIB), range(2, "a", size = difference - 101 * MIB)), voterCount = 1)

        // Range 1 weighs 100 MiB, and range 2 weighs too much to move. Half a MiB and a twentieth of the load is the margin.
        assertEquals(emptyList(), plansFor(nodes, listOf(range(1, "a", size = 99 * MIB)), voterCount = 1))
        assertEquals(emptyList(), plansWith(105 * MIB).filter { it.first == 1L })
        assertEquals(listOf(1L), plansWith(107 * MIB).map { it.first })
    }

    @Test
    fun `many empty ranges spread as well`() {
        val ranges = (1L..6L).map { range(it, "a", "b", "c") }

        assertEquals(1, plansFor(nodes("a", "b", "c", "d"), ranges).size)
    }

    @Test
    fun `the internal range moves like the others`() {
        val ranges = listOf(range(0, "a", "b", "c"), range(1, "a", "b", "c").copy(isSetAside = true))

        assertEquals(listOf(0L to Move("a", "d")), plansFor(nodes("a", "b", "c", "d"), ranges))
    }

    @Test
    fun `counts what is on its way to a node and away from it`() {
        val nodes = nodes("a", "b", "c", "d")
        val ranges = listOf(range(1, "a", size = 30 * MIB), range(2, "b", size = 5 * MIB), range(3, "b", size = 5 * MIB), range(4, "d", size = 6 * MIB))
        val running = mapOf<Long, MembersPlan>(1L to Move("a", "b"))

        // Node b is the smaller one until range 1 arrives. Then node a is empty.
        assertEquals(setOf("b"), plansFor(nodes, ranges, running, voterCount = 1).map { (it.second as Move).from }.toSet())
        assertEquals(setOf("a", "c"), plansFor(nodes, ranges + range(5, "d", size = 9 * MIB), running, voterCount = 1).map { it.second.newNode }.toSet())
    }

    @Test
    fun `does not balance while a node is down, but does while one is lost`() {
        val ranges = (1L..6L).map { range(it, "a", "b", "c") }
        val nodes = nodes("a", "b", "c", "d")

        assertEquals(emptyList(), plansFor(nodes + ("x" to down), ranges))
        assertEquals(1, plansFor(nodes + ("x" to lost), ranges).size)
    }

    @Test
    fun `does not balance before the size of every range is known`() {
        val ranges = (1L..6L).map { range(it, "a", "b", "c") }
        val nodes = nodes("a", "b", "c", "d")

        assertEquals(emptyList(), plansFor(nodes, ranges + range(7, "a", "b", "c").copy(sizeBytes = null)))
        // Nobody can measure a range that has no majority, so it must not hold up the others for good.
        assertEquals(1, plansFor(nodes + mapOf("x" to lost, "y" to lost), ranges + range(7, "a", "x", "y").copy(sizeBytes = null)).size)
    }

    @Test
    fun `runs four changes at most, and each node gets and gives away one at a time`() {
        val names = ('a'..'l').map(Char::toString)
        val nodes = nodes(*names.toTypedArray())
        val ranges = (1L..40L).map { range(it, names[(it % 4).toInt()], size = 10 * MIB) }

        val plans = plansFor(nodes, ranges, voterCount = 1).map { it.second as Move }
        assertEquals(4, plans.size)
        assertEquals(4, plans.map { it.from }.toSet().size)
        assertEquals(4, plans.map { it.to }.toSet().size)

        val running = mapOf<Long, MembersPlan>(1L to Move("b", "k"), 2L to Move("c", "l"), 3L to Move("d", "j"))
        assertEquals(listOf("a"), plansFor(nodes, ranges, running, voterCount = 1).map { (it.second as Move).from })
    }

    @Test
    fun `nothing moves while a lost copy waits for a busy node`() {
        val nodes = nodes("a", "b", "c", "d") + ("x" to lost)
        val heavy = (10L..15L).map { range(it, "a", "c", "d", size = 10 * MIB) }
        val copied = listOf(range(2, "a", "b", "x"), range(3, "a", "b", "x"))
        val running = mapOf<Long, MembersPlan>(2L to Replacement("x", "c"), 3L to Replacement("x", "d"))

        assertEquals("b", plansFor(nodes, heavy + copied, running).single().second.newNode)
        assertEquals(emptyList(), plansFor(nodes, heavy + copied + range(1, "a", "b", "x"), running))
    }

    /** The node that planned before began the copy, and its plan is not among those that run. */
    @Test
    fun `an unfinished copy keeps its node busy for other ranges`() {
        val nodes = nodes("a", "b", "c", "d") + ("x" to lost)
        val copying = range(1, "a", "b", "c", learners = setOf("d"))
        val light = (2L..8L).map { range(it, "a", "b", "c", size = 10 * MIB) }
        assertEquals(emptyList(), plansFor(nodes, light + copying))

        assertEquals(listOf(2L to Replacement("x", "d")), plansFor(nodes, listOf(range(2, "a", "b", "x", learners = setOf("d")), range(3, "a", "c", "x", learners = setOf("d")))))
    }

    @Test
    fun `a node that was too slow gets the copy only if there is no other`() {
        val slow = range(1, "a", "b", "y", learners = setOf("c")).copy(tooSlow = setOf("c"))
        val nodes = nodes("a", "b", "c") + ("y" to leaving)
        assertEquals(listOf(1L to Move("y", "c")), plansFor(nodes, listOf(slow)))

        val more = nodes + nodes("d")
        assertEquals(emptyList(), plansFor(more, listOf(slow)))
        assertEquals(listOf(1L to Removal("c", isLost = false)), plansFor(more, listOf(slow.copy(abandoned = setOf("c")))))
        assertEquals(listOf(1L to Move("y", "d")), plansFor(more, listOf(slow.copy(learners = emptySet()))))
        assertEquals(listOf(1L to Replacement("y", "d")), plansFor(more + ("y" to lost), listOf(slow)))
    }

    @Test
    fun `a range does not move for the balance to a node that was too slow`() {
        val nodes = nodes("a", "b", "c", "d")
        val ranges = (1L..4L).map { range(it, "a", "b", "c", size = 100 * MIB) }
        val slow = ranges.map { it.copy(tooSlow = setOf("d")) }

        assertEquals("d", (plansFor(nodes, ranges).single().second as Move).to)
        assertEquals(emptyList(), plansFor(nodes, slow))
        assertEquals(4L, plansFor(nodes, slow.dropLast(1) + ranges.last()).single().first)
    }

    @Test
    fun `a busy leaving node does not hold up another one`() {
        val nodes = nodes("a", "b", "c", "d") + mapOf("x" to leaving, "y" to leaving)
        val ranges = listOf(range(1, "a", "x", "b"), range(2, "x", "y", "a"))

        assertEquals(listOf(2L to Move("y", "d")), plansFor(nodes, ranges, running = mapOf(1L to Move("x", "c"))))
    }

    @Test
    fun `leaves a range without a majority alone, and one whose last change has just failed`() {
        val nodes = nodes("a", "b", "c", "d", "e") + mapOf("x" to lost, "y" to lost)

        assertEquals(emptyList(), plansFor(nodes, listOf(range(1, "a", "x", "y"), range(2, "a", "b", "x").copy(isSetAside = true))))
    }

    @Test
    fun `changes nothing while the planning node reaches only half of the nodes`() {
        val ranges = listOf(range(1, "a", "b", "x"))

        assertEquals(emptyList(), plansFor(nodes("a", "b", "c") + mapOf("x" to lost, "y" to lost, "z" to lost), ranges))
        assertEquals(1, plansFor(nodes("a", "b", "c") + mapOf("x" to lost, "y" to lost), ranges).size)
    }

    /** An operator has said that they are gone. If they still counted, removing them could never finish. */
    @Test
    fun `lost nodes that leave do not count for the majority`() {
        val gone = NodeView(NodeState.LEAVING, NodeHealth.LOST)
        val ranges = listOf(range(1, "a", "b", "x"), range(2, "b", "c", "y"), range(3, "a", "c", "z"))

        val plans = plansFor(nodes("a", "b", "c") + mapOf("x" to gone, "y" to gone, "z" to gone), ranges)

        assertEquals(setOf(Replacement("x", "c"), Replacement("y", "a"), Replacement("z", "b")), plans.map { it.second }.toSet())
        assertEquals(emptyList(), plansFor(nodes("a", "b") + mapOf("x" to gone, "y" to down, "z" to lost), listOf(range(1, "a", "b", "x"))))
    }

    private fun nodes(vararg ids: String): Map<String, NodeView> = ids.associateWith { up }

    private fun range(id: Long, vararg voters: String, learners: Set<String> = emptySet(), size: Long = 0) = RangeView(id, voters.toSet(), learners, size)

    private fun plansFor(nodes: Map<String, NodeView>, ranges: List<RangeView>, running: Map<Long, MembersPlan> = emptyMap(), voterCount: Int = 3) =
        planChanges(ClusterView(voterCount, nodes, ranges, running)).map { it.rangeId to it.plan }
}
