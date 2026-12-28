package com.dashbrains.stoneforge.range

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.raft.PeerStream
import com.dashbrains.stoneforge.raft.ReplicaMessage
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
        val sent = mutableListOf<ReplicaMessage.Holdings>()
        val acks = mutableListOf<ReplicaMessage.HoldingsAck>()
        var stream = PeerStream()
        var blocked = false
        val source = RangeAdvertisements("n1", 1, RangeLocations(), { mapOf("n2" to stream) }) { _, message ->
            sent += message as ReplicaMessage.Holdings
            stream.takeUnless { blocked }
        }
        val target = RangeAdvertisements("n2", 2, received, { emptyMap() }) { _, message ->
            acks += message as ReplicaMessage.HoldingsAck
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

        source.publish(ranges.map { it.copy(appliedIndex = 10) })
        assertEquals(2, sent.size, "advancing the data alone needs no report")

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

    private fun holding(range: KeyRange): RangeHolding {
        val members = GroupMembers(setOf("n1", "n2", "n3"), voting = setOf("n1", "n2", "n3"))

        return RangeHolding(range, appliedIndex = 1, members, membersIndex = 0, leader = "n1", term = 1)
    }
}
