package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.network.NodeMessage
import com.dashbrains.stoneforge.raft.PeerStream
import com.dashbrains.stoneforge.storage.GroupMembers
import com.dashbrains.stoneforge.storage.KeyRange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RangeAdvertisementsTest {

    @Test
    fun `a large report travels in parts and a new stream gets the full list again`() {
        val boundary = Bytes.of(ByteArray(600_000) { 1 })
        val ranges = listOf(KeyRange(1, Bytes.EMPTY, boundary), KeyRange(2, boundary, null)).map(::holding)
        val received = RangeLocations()
        val sent = mutableListOf<NodeMessage.Holdings>()
        val acks = mutableListOf<NodeMessage.HoldingsAck>()
        var stream = PeerStream()
        var blocked = false
        val source = RangeAdvertisements("n1", 1, RangeLocations(), { mapOf("n2" to stream) }) { _, message ->
            sent += message as NodeMessage.Holdings
            stream.takeUnless { blocked }
        }
        val target = RangeAdvertisements("n2", 2, received, { emptyMap() }) { _, message ->
            acks += message as NodeMessage.HoldingsAck
            stream
        }

        source.publish(ranges)
        source.publish(ranges)
        assertEquals(listOf(0, 1), sent.map { it.part })
        assertTrue(sent.all { it.full && it.parts == 2 })

        // The second part can arrive before the first. Neither alone describes the sender's holdings.
        target.receive("n1", sent[1])
        assertNull(received.rangeOf(boundary))
        target.receive("n1", sent[0])
        source.acknowledge("n2", acks.single())
        assertEquals(ranges[1], received.rangeOf(boundary))

        source.publish(ranges)
        assertEquals(2, sent.size, "nothing has changed")

        val newLeader = ranges.toMutableList().apply { this[0] = first().copy(leader = "n2", term = 2) }
        blocked = true
        source.publish(newLeader)
        assertFalse(sent.last().full)
        blocked = false
        source.publish(newLeader)
        assertTrue(sent.last().full)
        assertEquals(0, sent.last().part)

        stream = PeerStream()
        source.publish(newLeader)
        assertTrue(sent.last().full)
        assertEquals(0, sent.last().part)
    }

    /** The new process believes that the other node knows everything, so nothing else would correct it. */
    @Test
    fun `a late report of an earlier process is corrected`() {
        val ranges = KeyRange.cutAt(listOf(Bytes.ofUtf8("m"))).map(::holding)
        val received = RangeLocations()
        val late = NodeMessage.Holdings(incarnation = 100, revision = 9, part = 0, parts = 1, full = true, ranges.take(1))
        val (source, target) = connected(received)
        source.publish(ranges)
        assertEquals(setOf("n1"), received.holdersOf(2))

        target.receive("n1", late)
        assertEquals(emptySet(), received.holdersOf(2))

        source.publish(ranges)
        assertEquals(setOf("n1"), received.holdersOf(2))
    }

    @Test
    fun `a confirmation counts although a full report has followed it`() {
        val ranges = listOf(holding(KeyRange.ALL))
        val stream = PeerStream()
        val sent = mutableListOf<NodeMessage.Holdings>()
        val source = RangeAdvertisements("n1", 1, RangeLocations(), { mapOf("n2" to stream) }) { _, message ->
            sent += message as NodeMessage.Holdings
            stream
        }
        repeat(7) { source.publish(ranges) }
        assertEquals(listOf(true, true), sent.map { it.full }, "the node did not repeat a report without a confirmation")

        source.acknowledge("n2", NodeMessage.HoldingsAck(1, sent.first().revision))
        repeat(20) { source.publish(ranges) }
        assertEquals(2, sent.size)

        source.publish(listOf(ranges.single().copy(leader = "n2", term = 2)))
        assertFalse(sent.last().full)
    }

    @Test
    fun `a new size reaches the other nodes, and a node that holds nothing says so`() {
        val received = RangeLocations()
        val (source, _) = connected(received)
        assertFalse(received.hasReportOf("n1"))

        source.publish(emptyList())
        assertTrue(received.hasReportOf("n1"))
        source.publish(listOf(holding(KeyRange.ALL)))
        assertNull(received.sizeOf(1))
        // The confirmation of the report before arrives while that is still being sent, so the source waits a moment for another one.
        repeat(6) { source.publish(listOf(holding(KeyRange.ALL).copy(sizeBytes = 7))) }
        assertEquals(7, received.sizeOf(1))
    }

    /** Returns a sender and a receiver whose messages arrive at once. */
    private fun connected(received: RangeLocations): Pair<RangeAdvertisements, RangeAdvertisements> {
        val stream = PeerStream()
        lateinit var source: RangeAdvertisements
        val target = RangeAdvertisements("n2", 2, received, { emptyMap() }) { _, message ->
            source.acknowledge("n2", message as NodeMessage.HoldingsAck)
            stream
        }
        source = RangeAdvertisements("n1", 1, RangeLocations(), { mapOf("n2" to stream) }) { _, message ->
            target.receive("n1", message as NodeMessage.Holdings)
            stream
        }

        return source to target
    }

    private fun holding(range: KeyRange): RangeHolding {
        val members = GroupMembers.first(setOf("n1", "n2", "n3"), voting = setOf("n1", "n2", "n3"))

        return RangeHolding(range, members, members, membersIndex = 0, leader = "n1", term = 1)
    }
}
