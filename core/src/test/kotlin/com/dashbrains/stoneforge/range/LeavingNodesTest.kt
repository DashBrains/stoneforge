package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.StoreException
import com.dashbrains.stoneforge.raft.MembersStep
import com.dashbrains.stoneforge.raft.Removal
import com.dashbrains.stoneforge.raft.ReplicaId
import com.dashbrains.stoneforge.simulation.EventLoop
import com.dashbrains.stoneforge.storage.ClusterNode
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.KeyRange
import com.dashbrains.stoneforge.storage.NodeList
import com.dashbrains.stoneforge.storage.NodeState
import io.microraft.executor.RaftNodeExecutor
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LeavingNodesTest {
    private val loop = EventLoop()
    private var term: Int? = 1
    private var list = nodeList("old")
    private var reports = holdings(KeyRange.CLUSTER, KeyRange.ALL)
    private val asked = mutableListOf<Pair<Long, String>>()
    private val removed = mutableListOf<String>()
    private var failures = 0
    private var answer: (Long, Removal) -> CompletableFuture<MembersStep> = { id, _ ->
        CompletableFuture.completedFuture(MembersStep.Done(reports.single { it.range.id == id }.range.end))
    }

    private val leaving = LeavingNodes(
        copies = 1,
        leadingTerm = { term },
        nodes = { list },
        ranges = { reports },
        advance = { id, plan ->
            asked += id to plan.node
            answer(id, plan)
        },
        remove = remove@{ id ->
            if (failures-- > 0) return@remove CompletableFuture.failedFuture(StoreException.OutcomeUnknown())

            removed += id
            list = NodeList(list.version + 1, list.nodes + (id to list.nodes.getValue(id).copy(state = NodeState.REMOVED)))
            CompletableFuture.completedFuture(list)
        },
        executor = loop.executor(),
    ).also(LeavingNodes::start)

    @Test
    fun `a report that still names the node delays queries to the leaders`() {
        reports = listOf(holding(KeyRange.CLUSTER), holding(KeyRange.ALL, "old"))
        loop.runFor(3_000)
        assertTrue(asked.isEmpty())
        assertTrue(removed.isEmpty())

        reports = holdings(KeyRange.CLUSTER, KeyRange.ALL)
        loop.runFor(1_000)

        assertEquals(listOf(0L to "old", 1L to "old"), asked)
        assertEquals(listOf("old"), removed)
    }

    @Test
    fun `a range with a voter too few delays the removal`() {
        val learning = holding(KeyRange.ALL).let { it.copy(members = GroupMembers(it.members.all, emptySet())) }
        reports = listOf(holding(KeyRange.CLUSTER), learning)
        loop.runFor(3_000)
        assertTrue(asked.isEmpty())
        assertTrue(removed.isEmpty())

        reports = holdings(KeyRange.CLUSTER, KeyRange.ALL)
        loop.runFor(1_000)

        assertEquals(listOf("old"), removed)
    }

    @Test
    fun `an old report cannot prove that the node has left its range`() {
        answer = { id, _ ->
            val step = if (id == KeyRange.ALL.id) MembersStep.Refused("the range still needs the node") else MembersStep.Done(null)
            CompletableFuture.completedFuture(step)
        }
        loop.runFor(1_000)

        assertTrue(removed.isEmpty())
        assertEquals(listOf(0L to "old", 1L to "old"), asked)
    }

    @Test
    fun `the cluster range and at least one user range have to be heard of`() {
        for ((index, range) in listOf(KeyRange.CLUSTER, KeyRange.ALL).withIndex()) {
            term = index + 1
            reports = holdings(range)
            loop.runFor(1_000)
            assertEquals(range.id to "old", asked.last())
            assertTrue(removed.isEmpty())
        }
    }

    @Test
    fun `the end given by the leader reveals a gap after a split`() {
        val split = Bytes.ofUtf8("m")
        val last = KeyRange(3L, Bytes.ofUtf8("t"), end = null)
        val missing = KeyRange(2L, split, end = last.start)
        reports = holdings(KeyRange.CLUSTER, KeyRange.ALL, last)
        answer = { id, _ ->
            val end = when (id) {
                KeyRange.ALL.id -> split
                missing.id -> missing.end
                else -> null
            }
            CompletableFuture.completedFuture(MembersStep.Done(end))
        }
        loop.runFor(1_000)
        assertTrue(removed.isEmpty())
        loop.runFor(2_000)
        assertEquals(listOf(0L to "old", 1L to "old", 3L to "old"), asked)

        reports = holdings(KeyRange.CLUSTER, KeyRange.ALL.copy(end = split), missing, last)
        loop.runFor(1_000)

        assertEquals(listOf("old"), removed)
        assertEquals(missing.id to "old", asked.last())
    }

    @Test
    fun `removal waits for a leader that answers`() {
        val pending = CompletableFuture<MembersStep>()
        answer = { _, _ -> pending }
        loop.runFor(3_000)
        assertEquals(listOf(0L to "old"), asked)
        assertTrue(removed.isEmpty())

        pending.completeExceptionally(StoreException.Unavailable())
        answer = { _, _ -> CompletableFuture.completedFuture(MembersStep.Done(null)) }
        loop.runFor(1_000)

        assertEquals(listOf("old"), removed)
    }

    @Test
    fun `a leader that lost its term cannot finish an old proof`() {
        val pending = CompletableFuture<MembersStep>()
        answer = { id, _ -> if (id == KeyRange.ALL.id) pending else CompletableFuture.completedFuture(MembersStep.Done(null)) }
        loop.runFor(1_000)
        assertEquals(2, asked.size)

        term = null
        pending.complete(MembersStep.Done(null))
        loop.runFor(2_000)
        assertTrue(removed.isEmpty())
        assertEquals(2, asked.size)

        term = 3
        loop.runFor(1_000)
        assertEquals(4, asked.size)
        assertEquals(listOf("old"), removed)
    }

    @Test
    fun `a removal that could not be stored is tried again`() {
        failures = 2
        loop.runFor(2_000)
        assertTrue(removed.isEmpty())

        loop.runFor(1_000)
        assertEquals(listOf("old"), removed)
    }

    @Test
    fun `a stalled proof does not stop another node from leaving`() {
        list = nodeList("old", "other")
        val pending = CompletableFuture<MembersStep>()
        answer = { _, plan -> if (plan.node == "old") pending else CompletableFuture.completedFuture(MembersStep.Done(null)) }
        loop.runFor(1_000)
        assertEquals(listOf("other"), removed)

        pending.complete(MembersStep.Done(null))
        loop.runFor(0)
        assertEquals(listOf("other", "old"), removed)
    }

    private fun nodeList(vararg ids: String): NodeList {
        val records = ids.mapIndexed { index, id -> ClusterNode(id, null, index + 1L, NodeState.LEAVING) }
        return NodeList(1, records.associateBy(ClusterNode::id))
    }

    private fun holdings(vararg ranges: KeyRange) = ranges.map { holding(it) }
}

internal fun holding(range: KeyRange, vararg holders: String = arrayOf("live")): RangeHolding {
    val voters = holders.map { ReplicaId(it, 0) }.toSet()
    val members = GroupMembers(voters, voters)

    return RangeHolding(range, members, members, membersIndex = 1, leader = holders.first(), term = 1)
}

internal fun EventLoop.executor(): RaftNodeExecutor = object : RaftNodeExecutor {
    override fun execute(task: Runnable) = after(0, task::run)
    override fun submit(task: Runnable) = execute(task)
    override fun schedule(task: Runnable, delay: Long, timeUnit: TimeUnit) = after(timeUnit.toMillis(delay), task::run)
}
