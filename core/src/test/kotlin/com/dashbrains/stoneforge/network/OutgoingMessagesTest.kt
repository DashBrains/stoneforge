package com.dashbrains.stoneforge.network

import com.dashbrains.stoneforge.Bytes
import com.dashbrains.stoneforge.Entry
import com.dashbrains.stoneforge.network.proto.PeerMessage
import com.dashbrains.stoneforge.raft.ReplicaMessage
import com.dashbrains.stoneforge.storage.StatePart
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class OutgoingMessagesTest {

    private val groups = LinkedBlockingQueue<List<PeerMessage>>()

    /** The writer takes one of these after each group, so that a test decides when the network is ready again. */
    private val ready = Semaphore(0)

    private val outgoing = OutgoingMessages(maxWaitingBytes = 5 * 1024 * 1024) { group ->
        groups += group
        ready.acquire()
    }

    @Test
    fun `a message that comes alone leaves at once and the ones that wait meanwhile leave together in order`() {
        val messages = List(100) { message(it) }

        assertEquals(true, outgoing.add(messages.first()))
        assertEquals(messages.take(1), nextGroup())
        for (message in messages.drop(1)) assertEquals(true, outgoing.add(message))
        ready.release()

        assertEquals(messages.drop(1), nextGroup())
        ready.release()
    }

    @Test
    fun `a message that comes after the others have left does not wait`() {
        repeat(200) {
            outgoing.add(message(it))

            assertEquals(listOf(message(it)), nextGroup())
            ready.release()
        }
    }

    @Test
    fun `a group ends with the message that brings it to its limit`() {
        val large = List(5) { message(it, valueBytes = 600 * 1024) }

        outgoing.add(message(9))
        nextGroup()
        for (message in large) assertEquals(true, outgoing.add(message))
        ready.release(4)

        assertEquals(large.chunked(2), List(3) { nextGroup() })
    }

    @Test
    fun `refuses messages while too many wait and takes them again later`() {
        val large = message(1, valueBytes = 1024 * 1024)

        outgoing.add(message(9))
        nextGroup()
        assertEquals(List(5) { true } + false, List(6) { outgoing.add(large) })
        ready.release()
        nextGroup()

        assertEquals(true, outgoing.add(large))
        ready.release(9)
        assertEquals(List(5) { listOf(large) }, List(5) { nextGroup() })
    }

    private fun nextGroup() = assertNotNull(groups.poll(10, TimeUnit.SECONDS), "nothing left within 10 seconds")

    private fun message(number: Int, valueBytes: Int = 0): PeerMessage {
        val entry = Entry(Bytes.EMPTY, Bytes.of(ByteArray(valueBytes)))

        return PeerMessageCodec.encode(1, ReplicaMessage.Data(number.toLong(), viewId = 1, Bytes.EMPTY, StatePart(1, 1, listOf(entry), nextKey = null)))
    }
}
