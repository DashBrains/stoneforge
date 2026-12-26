package com.dashbrains.stoneforge.raft

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Consistency
import com.dashbrains.stoneforge.Scan
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** How strong and best-effort reads share the checks that they make with the leader. */
internal class SharedChecksTest : FollowerTest() {

    @Test
    fun `reads that wait together share one request`() {
        val first = replica.get(key)
        val firstRequest = awaitRequest<ReplicaMessage.ReadIndexRequest>()
        val others = List(100) { replica.get(key) } + replica.getMany(listOf(key, key)) + replica.scan(Scan(key, end = null, limit = 1))
        loop.runFor(10)
        assertEquals(emptyList(), sent)

        answer(ReplicaMessage.ReadIndex(firstRequest.callId, index = 0))
        assertEquals(true, first.isDone)
        answer(ReplicaMessage.ReadIndex(awaitRequest<ReplicaMessage.ReadIndexRequest>().callId, index = 0))

        assertEquals(setOf(true), others.map { it.isDone }.toSet())
        assertEquals(emptyList(), sent)
    }

    /** The leader can acknowledge a write after it answered the first check and before the second read starts. */
    @Test
    fun `a check does not answer a read that joined while it ran`() {
        val before = replica.get(key)
        val first = awaitRequest<ReplicaMessage.ReadIndexRequest>()
        val during = replica.get(key)
        loop.runFor(10)

        answer(ReplicaMessage.ReadIndex(first.callId, index = 0))
        assertEquals(listOf(true, false), listOf(before, during).map { it.isDone })

        answer(ReplicaMessage.ReadIndex(awaitRequest<ReplicaMessage.ReadIndexRequest>().callId, index = 1))
        replicate(commitIndex = 0, writes = 1)
        assertEquals(false, during.isDone)
        replicate(commitIndex = 1)
        assertEquals(listOf(null, value), listOf(before, during).map { it.getNow(value) })
    }

    @Test
    fun `a late answer counts only for the reads that waited when its check started`() {
        val early = replica.get(key)
        val first = awaitRequest<ReplicaMessage.ReadIndexRequest>()
        val late = replica.get(key)
        val second = awaitRequest<ReplicaMessage.ReadIndexRequest>()

        answer(ReplicaMessage.ReadIndex(first.callId, index = 0))
        assertEquals(listOf(true, false), listOf(early, late).map { it.isDone })

        answer(ReplicaMessage.ReadIndex(second.callId, index = 0))
        assertEquals(true, late.isDone)
        assertEquals(emptyList(), sent)
    }

    @Test
    fun `a later check also serves the reads of a lost one`() {
        val early = replica.get(key)
        awaitRequest<ReplicaMessage.ReadIndexRequest>()
        loop.runFor(300)
        val late = replica.get(key)

        assertEquals(true, loop.runUntil(750) { sent.isNotEmpty() }, "the lost request held up a later read")
        answer(ReplicaMessage.ReadIndex(awaitRequest<ReplicaMessage.ReadIndexRequest>().callId, index = 0))

        assertEquals(listOf(true, true), listOf(early, late).map { it.isDone })
    }

    @Test
    fun `a new leader is asked at the next tick`() {
        val call = replica.get(key)
        awaitRequest<ReplicaMessage.ReadIndexRequest>()

        replicate(commitIndex = 0, leader = "n3", term = 2)
        assertEquals(true, loop.runUntil(150) { sent.isNotEmpty() }, "the new leader was not asked soon")
        assertEquals("n3", targets.last())
        answer(ReplicaMessage.ReadIndex(awaitRequest<ReplicaMessage.ReadIndexRequest>().callId, index = 0))

        assertEquals(true, call.isDone)
    }

    @Test
    fun `a failed check ends only the best-effort reads that it could have served`() {
        val reads = List(2) { replica.get(key, if (it == 0) Consistency.BEST_EFFORT else Consistency.STRONG) }
        val first = awaitRequest<ReplicaMessage.ReadIndexRequest>()
        loop.runFor(10)
        assertEquals(emptyList(), sent)
        val late = replica.get(key, Consistency.BEST_EFFORT)
        loop.runFor(10)

        answer(ReplicaMessage.CallFailed(first.callId, hadNoEffect = true))
        assertEquals(listOf(true, false, false), (reads + late).map { it.isDone })

        val second = awaitRequest<ReplicaMessage.ReadIndexRequest>()
        answer(ReplicaMessage.CallFailed(second.callId, hadNoEffect = true))
        assertEquals(listOf(true, false, true), (reads + late).map { it.isDone })

        assertEquals(true, loop.runUntil(150) { sent.isNotEmpty() }, "the strong read did not ask again soon")
        answer(ReplicaMessage.ReadIndex(awaitRequest<ReplicaMessage.ReadIndexRequest>().callId, index = 0))
        assertEquals(true, reads.last().isDone)
    }

    @Test
    fun `reads that gave up do not hold up the next one`() {
        val abandoned = replica.get(key, Consistency.BEST_EFFORT)
        awaitRequest<ReplicaMessage.ReadIndexRequest>()
        assertEquals(true, loop.runUntil(1_100) { abandoned.isDone })
        loop.runFor(200)
        sent.clear()

        val next = replica.get(key)
        loop.runFor(10)
        answer(ReplicaMessage.ReadIndex(assertIs<ReplicaMessage.ReadIndexRequest>(sent.removeFirst()).callId, index = 0))

        assertEquals(true, next.isDone)
    }

    @Test
    fun `reads that wait for different entries are answered in order`() {
        val first = replica.get(key)
        answer(ReplicaMessage.ReadIndex(awaitRequest<ReplicaMessage.ReadIndexRequest>().callId, index = 1))
        val second = replica.get(key)
        answer(ReplicaMessage.ReadIndex(awaitRequest<ReplicaMessage.ReadIndexRequest>().callId, index = 2))

        replicate(commitIndex = 0, writes = 2)
        assertEquals(listOf(false, false), listOf(first, second).map { it.isDone })
        replicate(commitIndex = 1)
        assertEquals(listOf(true, false), listOf(first, second).map { it.isDone })
        replicate(commitIndex = 2)
        assertEquals(true, second.isDone)
        assertEquals(emptyList(), sent)
    }
}
