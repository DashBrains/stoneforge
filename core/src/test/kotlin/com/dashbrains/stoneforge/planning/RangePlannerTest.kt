package com.dashbrains.stoneforge.planning

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.raft.MembersPlan
import com.dashbrains.stoneforge.raft.MembersStep
import com.dashbrains.stoneforge.raft.Move
import com.dashbrains.stoneforge.raft.Removal
import com.dashbrains.stoneforge.raft.Replacement
import com.dashbrains.stoneforge.range.RangeHolding
import com.dashbrains.stoneforge.range.RangeLocations
import com.dashbrains.stoneforge.simulation.EventLoop
import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeList
import com.dashbrains.stoneforge.storage.NodeState
import java.time.Duration
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val SECOND = 1_000L
private const val MINUTE = 60 * SECOND
private const val HOUR = 60 * MINUTE

/** The nodes `a` to `d`, and one range on the first three of them. `a` plans. */
class RangePlannerTest {
    private val loop = EventLoop()
    private val locations = RangeLocations()
    private var ids = setOf("a", "b", "c", "d")
    private var reachable = setOf("b", "c", "d")
    private var leaving = emptySet<String>()
    private var isLeading = true
    private var membersIndex = 0L
    private val startedRanges = mutableListOf<Long>()
    private val started = mutableListOf<Pair<MembersPlan, CompletableFuture<MembersStep.Done>>>()

    private val planner = RangePlanner(
        nodeId = "a",
        voterCount = 3,
        isLeading = { isLeading },
        nodes = { NodeList(1, ids.associateWith { ClusterNode(it, null, 1, state = if (it in leaving) NodeState.LEAVING else NodeState.ACTIVE) }) },
        memberIds = { ids },
        reachable = { reachable },
        locations = locations,
        change = { rangeId, plan ->
            startedRanges += rangeId
            CompletableFuture<MembersStep.Done>().also { started += plan to it }
        },
        lostAfter = Duration.ofMinutes(5),
        executor = loop.executor,
        nanoTime = loop.nanoTime,
    )

    init {
        report(voters = setOf("a", "b", "c"))
        planner.start()
    }

    @Test
    fun `replaces a lost node only after the whole time`() {
        reachable = setOf("b", "d")
        loop.runFor(5 * MINUTE - SECOND)
        assertEquals(emptyList(), started)

        loop.runFor(2 * SECOND)
        assertEquals(listOf<MembersPlan>(Replacement("c", "d")), started.map { it.first })
    }

    @Test
    fun `only the node that leads the list of nodes plans`() {
        isLeading = false
        reachable = setOf("b", "d")
        loop.runFor(6 * MINUTE)
        assertEquals(emptyList(), started)

        // It has counted the time all along.
        isLeading = true
        loop.runFor(SECOND)
        assertEquals(1, started.size)
    }

    @Test
    fun `a node that loses the lead cancels its changes`() {
        leaving = setOf("c")
        loop.runFor(SECOND)
        assertFalse(started.single().second.isDone)

        isLeading = false
        loop.runFor(SECOND)
        assertTrue(started.single().second.isCancelled)

        isLeading = true
        loop.runFor(SECOND)
        assertEquals(listOf<MembersPlan>(Move("c", "d"), Move("c", "d")), started.map { it.first })
    }

    @Test
    fun `a leaving node that does not answer is lost sooner`() {
        leaving = setOf("c")
        reachable = setOf("b", "d")
        loop.runFor(29 * SECOND)
        assertEquals(emptyList(), started)

        loop.runFor(2 * SECOND)
        assertEquals(listOf<MembersPlan>(Replacement("c", "d")), started.map { it.first })
    }

    @Test
    fun `a replacement ends when the lost node is back`() {
        reachable = setOf("b", "d")
        loop.runFor(5 * MINUTE + SECOND)
        reachable = setOf("b", "c", "d")
        loop.runFor(SECOND)

        assertTrue(started.single().second.isCancelled)
        report(voters = setOf("a", "b", "c"), learners = setOf("d"))
        loop.runFor(MINUTE)
        assertEquals(Removal("d", isLost = false), started.last().first, "the learner that nobody needs stays")
    }

    @Test
    fun `gives up a change whose nodes do not answer`() {
        leaving = setOf("c")
        loop.runFor(SECOND)
        reachable = setOf("c", "d")
        loop.runFor(2 * MINUTE)
        assertFalse(started.single().second.isDone, "two of three voters are enough")

        reachable = setOf("b", "c")
        loop.runFor(MINUTE - SECOND)
        assertFalse(started.single().second.isDone)
        loop.runFor(2 * SECOND)

        assertTrue(started.single().second.isCancelled)
    }

    @Test
    fun `gives up a copy that takes too long and starts again only after a pause`() {
        leaving = setOf("c")
        report(voters = setOf("a", "b", "c"), sizeBytes = 600L shl 20)
        loop.runFor(MINUTE)
        report(voters = setOf("a", "b", "c"), learners = setOf("d"), sizeBytes = 600L shl 20)

        // Ten minutes, and ten more for 600 MiB. The new learner was progress.
        loop.runFor(20 * MINUTE - SECOND)
        assertFalse(started.single().second.isDone)
        loop.runFor(2 * SECOND)
        assertTrue(started.single().second.isCancelled)

        loop.runFor(MINUTE - 5 * SECOND)
        assertEquals(1, started.size)
        loop.runFor(6 * SECOND)
        assertEquals(2, started.size)
    }

    @Test
    fun `a node that takes too long makes way for another one`() {
        ids += "e"
        reachable += "e"
        leaving = setOf("c")
        report(voters = setOf("a", "b", "c"))
        loop.runFor(SECOND)
        report(voters = setOf("a", "b", "c"), learners = setOf("d"))
        loop.runFor(12 * MINUTE)
        assertEquals(listOf(Move("c", "d"), Removal("d", isLost = false)), started.map { it.first })

        started.last().second.complete(MembersStep.Done(end = null))
        report(voters = setOf("a", "b", "c"))
        loop.runFor(2 * SECOND)
        assertEquals(Move("c", "e"), started.last().first)

        // The second one goes on although it is slow as well. A change of nodes would throw away what it has.
        report(voters = setOf("a", "b", "c"), learners = setOf("e"))
        loop.runFor(60 * MINUTE)
        assertTrue(started.size > 5)
        assertEquals(setOf<MembersPlan>(Move("c", "e")), started.drop(2).map { it.first }.toSet())
    }

    @Test
    fun `the balance avoids a slow node for a day, one range at a time`() {
        for (node in listOf("a", "b", "c")) locations.update(node, listOf(1L, 2L).map(::largeRange), emptySet(), full = true)
        loop.runFor(4 * HOUR)
        assertEquals(setOf(1L, 2L), startedRanges.toSet())
        assertEquals(2, started.size)

        loop.runFor(24 * HOUR)
        assertEquals(4, started.size)
        assertTrue(started.all { (it.first as Move).to == "d" })
    }

    /** Its first report can take a while, and the others may count on its copies meanwhile. */
    @Test
    fun `a node that answers but has not reported yet is not lost`() {
        val silent = RangeLocations()
        val plans = mutableListOf<MembersPlan>()
        for (id in listOf("a", "b", "d")) silent.update(id, if (id == "d") emptyList() else listOf(holding(setOf("a", "b", "c"), emptySet(), 0)), emptySet(), full = true)
        RangePlanner(
            "a", 3, { true }, { NodeList(1, ids.associateWith { ClusterNode(it, null, 1) }) }, { ids }, { ids - "a" }, silent,
            { _, plan -> CompletableFuture<MembersStep.Done>().also { plans += plan } }, Duration.ofMinutes(5), loop.executor, loop.nanoTime,
        ).start()

        loop.runFor(HOUR)
        assertEquals(emptyList(), plans)
    }

    @Test
    fun `tries again a few seconds after a refusal`() {
        leaving = setOf("c")
        loop.runFor(SECOND)
        started.single().second.completeExceptionally(IllegalArgumentException("refused"))

        loop.runFor(4 * SECOND)
        assertEquals(1, started.size)
        loop.runFor(3 * SECOND)
        assertEquals(2, started.size)
    }

    /** The reports are a moment behind. A decision for the members from before would repeat the change. */
    @Test
    fun `a finished change counts until the reports show it`() {
        leaving = setOf("c")
        loop.runFor(SECOND)
        started.single().second.complete(MembersStep.Done(end = null))
        loop.runFor(5 * SECOND)
        assertEquals(1, started.size)

        report(voters = setOf("a", "b", "d"))
        loop.runFor(MINUTE)
        assertEquals(1, started.size)
    }

    /** The node that planned before can still be at work. */
    @Test
    fun `leaves an unknown learner alone at first`() {
        report(voters = setOf("a", "b", "c"), learners = setOf("d"))
        loop.runFor(30 * SECOND)
        assertEquals(emptyList(), started)

        loop.runFor(2 * SECOND)
        assertEquals(listOf<MembersPlan>(Removal("d", isLost = false)), started.map { it.first })
    }

    @Test
    fun `gives nothing to a node that has not reported its ranges`() {
        val silent = RangeLocations()
        silent.update("a", listOf(holding(setOf("a", "b"), emptySet(), 0)), emptySet(), full = true)
        val plans = mutableListOf<MembersPlan>()
        RangePlanner(
            "a", 3, { true }, { NodeList(1, listOf("a", "b", "c").associateWith { ClusterNode(it, null, 1) }) }, { setOf("a", "b", "c") },
            { setOf("b", "c") }, silent,
            { _, plan -> CompletableFuture<MembersStep.Done>().also { plans += plan } }, Duration.ofMinutes(5), loop.executor, loop.nanoTime,
        ).start()
        silent.update("b", emptyList(), emptySet(), full = true)
        loop.runFor(10 * SECOND)
        assertEquals(emptyList(), plans)

        silent.update("c", emptyList(), emptySet(), full = true)
        loop.runFor(SECOND)
        assertEquals(listOf<MembersPlan>(Replacement(null, "c")), plans)
    }

    private fun report(voters: Set<String>, learners: Set<String> = emptySet(), sizeBytes: Long = 0) {
        membersIndex++
        val holding = holding(voters, learners, sizeBytes)
        for (node in ids) locations.update(node, if (node in voters + learners) listOf(holding) else emptyList(), emptySet(), full = true)
    }

    private fun largeRange(id: Long): RangeHolding {
        val members = GroupMembers.first(setOf("a", "b", "c"), setOf("a", "b", "c"))
        val middle = Bytes.ofUtf8("m")
        val range = if (id == 1L) KeyRange(id, Bytes.EMPTY, middle) else KeyRange(id, middle, null)

        return RangeHolding(range, members, members, membersIndex = 100, leader = "a", term = 1, sizeBytes = 600L shl 20)
    }

    private fun holding(voters: Set<String>, learners: Set<String>, sizeBytes: Long): RangeHolding {
        val members = GroupMembers.first(voters + learners, voters)

        return RangeHolding(KeyRange(1, Bytes.EMPTY, null), members, members, membersIndex, leader = "a", term = 1, sizeBytes)
    }
}
