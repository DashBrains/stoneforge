package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.raft.CallTime
import com.dashbrains.stoneforge.raft.PeerStream
import com.dashbrains.stoneforge.raft.PendingCalls
import com.dashbrains.stoneforge.raft.RangeRead
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.simulation.EventLoop
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.KeyRange
import io.microraft.executor.RaftNodeExecutor
import java.util.Random
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RemoteReadsTest {
    private val loop = EventLoop()
    private val voters = setOf("n1", "n2", "n3")
    private val members = GroupMembers(voters, voting = voters)
    private val locations = RangeLocations()
    private val sent = mutableListOf<Request>()
    private val executor = object : RaftNodeExecutor {
        override fun execute(task: Runnable) = loop.after(0, task::run)
        override fun submit(task: Runnable) = execute(task)
        override fun schedule(task: Runnable, delay: Long, timeUnit: TimeUnit) = loop.after(timeUnit.toMillis(delay), task::run)
    }
    private val reads = RemoteReads("n5", locations, PendingCalls(executor), Random(1)) { target, _, message ->
        sent += Request(target, message as ReplicaMessage.ReadRequest)
        PeerStream()
    }

    init {
        val holding = RangeHolding(KeyRange.ALL, members, members, membersIndex = 0, leader = "n1", term = 1)
        for (id in voters) locations.update(id, listOf(holding), emptySet(), full = true)
    }

    @Test
    fun `a refused best effort read asks the other voters before it accepts old data`() {
        startBestEffort()
        assertEquals("n1", sent.single().target)

        refuse(sent[0])
        refuse(sent[1])

        assertEquals(voters, sent.map { it.target }.toSet())
        assertTrue(sent.all { it.message.consistency == Consistency.BEST_EFFORT })
    }

    @Test
    fun `refusals do not postpone the moment at which a best effort read accepts old data`() {
        val call = startBestEffort()
        loop.runFor(500)
        refuse(sent.single())
        val second = sent.last()
        assertEquals(Consistency.BEST_EFFORT, second.message.consistency)
        assertTrue(second.message.ticksLeft < sent.first().message.ticksLeft, "the next voter has only the rest of the time")

        loop.runFor(600)

        val fallback = sent.drop(2)
        assertEquals(voters - second.target, fallback.map { it.target }.toSet())
        assertTrue(fallback.all { it.message.consistency == Consistency.EVENTUAL })
        assertFalse(call.isDone)
    }

    @Test
    fun `a best effort read accepts old data after a second of nothing but refusals`() {
        startBestEffort()
        repeat(9) {
            sent.filterNot(Request::isRefused).forEach(::refuse)
            loop.runFor(100)
        }
        assertTrue(sent.all { it.message.consistency == Consistency.BEST_EFFORT })

        val open = sent.single { !it.isRefused }
        loop.runFor(200)

        val weak = sent.filter { it.message.consistency == Consistency.EVENTUAL }
        assertEquals(voters - open.target, weak.map { it.target }.toSet())
    }

    private fun startBestEffort() =
        reads.read(KeyRange.ALL.id, RangeRead.Keys(listOf(Bytes.ofUtf8("a"))), Consistency.BEST_EFFORT, CallTime(2 * READ_ATTEMPT_TICKS + 1)) { it }
            .also { loop.runFor(0) }

    private fun refuse(request: Request) {
        request.isRefused = true
        reads.receive(request.target, KeyRange.ALL.id, ReplicaMessage.CallFailed(request.message.callId, hadNoEffect = true))
    }

    private class Request(val target: String, val message: ReplicaMessage.ReadRequest) {
        var isRefused = false
    }
}
