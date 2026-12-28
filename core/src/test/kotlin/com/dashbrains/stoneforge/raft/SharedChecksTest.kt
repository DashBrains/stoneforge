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
    fun `four checks can run and later reads share the next one`() {
        val active = List(4) { replica.get(key) }
        loop.runFor(10)
        val requests = List(4) { assertIs<ReplicaMessage.ReadIndexRequest>(sent.removeFirst()) }
        val others = List(100) { replica.get(key) } + replica.getMany(listOf(key, key)) + replica.scan(Scan(key, end = null, limit = 1))
        loop.runFor(10)
        assertEquals(emptyList(), sent)

        answer(ReplicaMessage.ReadIndex(requests[2].callId, index = 0))
        assertEquals(listOf(true, true, true, false), active.map { it.isDone })
        val next = assertIs<ReplicaMessage.ReadIndexRequest>(sent.single())
        sent.clear()
        assertEquals(setOf(false), others.map { it.isDone }.toSet())

        answer(ReplicaMessage.ReadIndex(next.callId, index = 0))
        assertEquals(true, active.last().isDone)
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
    fun `out of order and repeated answers cannot release newer reads or bypass log apply`() {
        val reads = List(4) { replica.get(key) }
        loop.runFor(10)
        val requests = List(4) { assertIs<ReplicaMessage.ReadIndexRequest>(sent.removeFirst()) }

        answer(ReplicaMessage.ReadIndex(requests[2].callId, index = 1))
        answer(ReplicaMessage.ReadIndex(requests[0].callId, index = 0))
        answer(ReplicaMessage.ReadIndex(requests[2].callId, index = 0))
        assertEquals(List(4) { false }, reads.map { it.isDone })

        replicate(commitIndex = 0, writes = 2)
        replicate(commitIndex = 1)
        loop.runFor(100)
        assertEquals(listOf(true, true, true, false), reads.map { it.isDone })

        answer(ReplicaMessage.ReadIndex(requests[3].callId, index = 2))
        assertEquals(false, reads.last().isDone)
        replicate(commitIndex = 2)
        assertEquals(true, reads.last().isDone)
        assertEquals(emptyList(), sent)
    }

    @Test
    fun `a later check also serves the reads of a lost one`() {
        val early = replica.get(key)
        awaitRequest<ReplicaMessage.ReadIndexRequest>()
        loop.runFor(300)
        val late = replica.get(key)

        loop.runFor(10)
        assertEquals(1, sent.size, "the lost request held up a later read")
        answer(ReplicaMessage.ReadIndex(awaitRequest<ReplicaMessage.ReadIndexRequest>().callId, index = 0))

        assertEquals(listOf(true, true), listOf(early, late).map { it.isDone })
    }

    @Test
    fun `the first lost check frees a slot while the newer checks still wait`() {
        val early = replica.get(key)
        val first = awaitRequest<ReplicaMessage.ReadIndexRequest>()
        loop.runFor(300)
        val active = List(3) { replica.get(key) }
        loop.runFor(10)
        val requests = List(3) { assertIs<ReplicaMessage.ReadIndexRequest>(sent.removeFirst()) }
        val waiting = replica.get(key)

        loop.runFor(500)
        assertEquals(emptyList(), sent)
        assertEquals(true, loop.runUntil(250) { sent.isNotEmpty() }, "the newest check held all slots open")
        val next = awaitRequest<ReplicaMessage.ReadIndexRequest>()

        answer(ReplicaMessage.ReadIndex(first.callId, index = 0))
        assertEquals(listOf(true, false, false, false, false), (listOf(early) + active + waiting).map { it.isDone })
        answer(ReplicaMessage.ReadIndex(requests.last().callId, index = 0))
        assertEquals(false, waiting.isDone)
        answer(ReplicaMessage.ReadIndex(next.callId, index = 0))
        assertEquals(true, waiting.isDone)
    }

    @Test
    fun `a new leader is asked at the next tick even when every slot was in use`() {
        val active = List(4) { replica.get(key) }
        loop.runFor(10)
        val requests = List(4) { assertIs<ReplicaMessage.ReadIndexRequest>(sent.removeFirst()) }
        val waiting = replica.get(key)

        replicate(commitIndex = 0, leader = "n3", term = 2)
        assertEquals(true, loop.runUntil(150) { sent.isNotEmpty() }, "the new leader was not asked soon")
        assertEquals("n3", targets.last())
        val next = awaitRequest<ReplicaMessage.ReadIndexRequest>()

        answer(ReplicaMessage.ReadIndex(requests[2].callId, index = 0))
        answer(ReplicaMessage.CallFailed(requests[3].callId, hadNoEffect = true))
        assertEquals(listOf(true, true, true, false, false), (active + waiting).map { it.isDone })
        assertEquals(emptyList(), sent)

        replica.receive("n3", ReplicaMessage.ReadIndex(next.callId, index = 0))
        loop.runFor(10)
        assertEquals(List(5) { true }, (active + waiting).map { it.isDone })
    }

    @Test
    fun `the same leader in a new term is asked at the next tick`() {
        val active = List(4) { replica.get(key) }
        loop.runFor(10)
        assertEquals(4, sent.size)
        sent.clear()
        val waiting = replica.get(key)

        replicate(commitIndex = 0, term = 2)
        assertEquals(true, loop.runUntil(150) { sent.isNotEmpty() }, "the checks of the old term held all slots")

        answer(ReplicaMessage.ReadIndex(awaitRequest<ReplicaMessage.ReadIndexRequest>().callId, index = 0))
        assertEquals(List(5) { true }, (active + waiting).map { it.isDone })
    }

    @Test
    fun `a best-effort read gives up only when no running check can serve it`() {
        val early = replica.get(key, Consistency.BEST_EFFORT)
        val first = awaitRequest<ReplicaMessage.ReadIndexRequest>()
        val strong = replica.get(key)
        val second = awaitRequest<ReplicaMessage.ReadIndexRequest>()
        val late = replica.get(key, Consistency.BEST_EFFORT)
        val third = awaitRequest<ReplicaMessage.ReadIndexRequest>()

        answer(ReplicaMessage.CallFailed(first.callId, hadNoEffect = true))
        assertEquals(listOf(false, false, false), listOf(early, strong, late).map { it.isDone })
        answer(ReplicaMessage.CallFailed(third.callId, hadNoEffect = true))
        assertEquals(listOf(false, false, true), listOf(early, strong, late).map { it.isDone })
        answer(ReplicaMessage.CallFailed(second.callId, hadNoEffect = true))
        assertEquals(listOf(true, false, true), listOf(early, strong, late).map { it.isDone })
        assertEquals(emptyList(), sent)

        assertEquals(true, loop.runUntil(150) { sent.isNotEmpty() }, "the strong read did not ask again soon")
        answer(ReplicaMessage.ReadIndex(awaitRequest<ReplicaMessage.ReadIndexRequest>().callId, index = 0))
        assertEquals(true, strong.isDone)
    }

    @Test
    fun `a best-effort read returns current data after a newer check failed`() {
        val read = replica.get(key, Consistency.BEST_EFFORT)
        val first = awaitRequest<ReplicaMessage.ReadIndexRequest>()
        replica.get(key)
        val second = awaitRequest<ReplicaMessage.ReadIndexRequest>()

        answer(ReplicaMessage.CallFailed(second.callId, hadNoEffect = true))
        answer(ReplicaMessage.ReadIndex(first.callId, index = 1))
        assertEquals(false, read.isDone)

        replicate(commitIndex = 0, writes = 1)
        replicate(commitIndex = 1)
        assertEquals(value, read.getNow(null))
    }

    @Test
    fun `a refusal opens a slot for reads that have not had a check`() {
        val active = List(4) { replica.get(key) }
        loop.runFor(10)
        val requests = List(4) { assertIs<ReplicaMessage.ReadIndexRequest>(sent.removeFirst()) }
        val waiting = replica.get(key)
        loop.runFor(10)
        assertEquals(emptyList(), sent)

        answer(ReplicaMessage.CallFailed(requests[1].callId, hadNoEffect = true))
        val next = assertIs<ReplicaMessage.ReadIndexRequest>(sent.single())
        assertEquals(List(5) { false }, (active + waiting).map { it.isDone })

        answer(ReplicaMessage.ReadIndex(next.callId, index = 0))
        assertEquals(List(5) { true }, (active + waiting).map { it.isDone })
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
    fun `a read that gives up frees the slot for an unused check`() {
        val abandoned = replica.get(key, Consistency.STRONG, CallTime(ticksLeft = 1))
        val first = awaitRequest<ReplicaMessage.ReadIndexRequest>()
        val active = List(3) { replica.get(key) }
        loop.runFor(10)
        assertEquals(3, sent.size)
        sent.clear()
        val waiting = replica.get(key)
        loop.runFor(10)
        assertEquals(emptyList(), sent)

        assertEquals(true, loop.runUntil(150) { abandoned.isDone })
        val next = assertIs<ReplicaMessage.ReadIndexRequest>(sent.single())

        answer(ReplicaMessage.ReadIndex(first.callId, index = 0))
        assertEquals(List(4) { false }, (active + waiting).map { it.isDone })
        answer(ReplicaMessage.ReadIndex(next.callId, index = 0))
        assertEquals(List(4) { true }, (active + waiting).map { it.isDone })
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

    @Test
    fun `a newer answer can serve older reads at a lower log index`() {
        val first = replica.get(key)
        val firstRequest = awaitRequest<ReplicaMessage.ReadIndexRequest>()
        val second = replica.get(key)
        val secondRequest = awaitRequest<ReplicaMessage.ReadIndexRequest>()

        answer(ReplicaMessage.ReadIndex(firstRequest.callId, index = 2))
        answer(ReplicaMessage.ReadIndex(secondRequest.callId, index = 1))
        assertEquals(listOf(false, false), listOf(first, second).map { it.isDone })

        replicate(commitIndex = 0, writes = 2)
        replicate(commitIndex = 1)
        loop.runFor(100)
        assertEquals(listOf(true, true), listOf(first, second).map { it.isDone })
    }
}
